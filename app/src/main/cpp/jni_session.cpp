/*
 * jni_session.cpp Ã¢â‚¬â€ aasdk session lifecycle + JNI callback dispatch.
 *
 * This is the core integration: creates the aasdk pipeline, implements
 * all AA channel event handlers, and fires JNI callbacks to Kotlin.
 *
 * Based on bridge/openautolink/headless/src/live_session.cpp Ã¢â‚¬â€ same
 * aasdk API calls, but output goes to JNI instead of OAL TCP.
 */
#include "jni_session.h"
#include "jni_transport.h"
#include "jni_channel_handlers.h"
#include "gal_video_policy.h"
#include "gal_version_policy.h"
#include "openautolink/ev_connector_mapping.h"
#include "openautolink/gear_mapping.h"

#include <android/log.h>
#include <algorithm>
#include <cmath>
#include <utility>
#include <sstream>
#include <vector>

// Protobuf messages for SDR building
#include <aap_protobuf/service/Service.pb.h>
#include <aap_protobuf/service/control/message/ServiceDiscoveryResponse.pb.h>
#include <aap_protobuf/service/control/message/ChannelOpenResponse.pb.h>
#include <aap_protobuf/service/control/message/AuthResponse.pb.h>
#include <aap_protobuf/service/control/message/AudioFocusNotification.pb.h>
#include <aap_protobuf/service/control/message/NavFocusNotification.pb.h>
#include <aap_protobuf/service/control/message/PingResponse.pb.h>
#include <aap_protobuf/service/control/message/PingRequest.pb.h>
#include <aap_protobuf/service/control/message/ByeByeResponse.pb.h>
#include <aap_protobuf/service/control/message/DriverPosition.pb.h>
#include <aap_protobuf/service/media/shared/message/Config.pb.h>
#include <aap_protobuf/service/media/source/message/Ack.pb.h>
#include <aap_protobuf/service/media/video/message/VideoFocusNotification.pb.h>
#include <aap_protobuf/service/media/sink/MediaSinkService.pb.h>
#include <aap_protobuf/service/media/sink/message/VideoConfiguration.pb.h>
#include <aap_protobuf/service/media/sink/message/VideoCodecResolutionType.pb.h>
#include <aap_protobuf/service/media/sink/message/VideoFrameRateType.pb.h>
#include <aap_protobuf/service/sensorsource/SensorSourceService.pb.h>
#include <aap_protobuf/service/inputsource/InputSourceService.pb.h>
#include <aap_protobuf/service/bluetooth/BluetoothService.pb.h>
#include <aap_protobuf/service/bluetooth/message/BluetoothPairingMethod.pb.h>
#include <aap_protobuf/service/inputsource/message/TouchScreenType.pb.h>
#include <aap_protobuf/service/navigationstatus/NavigationStatusService.pb.h>
#include <aap_protobuf/shared/MessageStatus.pb.h>

#include <aap_protobuf/service/inputsource/message/InputReport.pb.h>
#include <aap_protobuf/service/inputsource/message/TouchEvent.pb.h>
#include <aap_protobuf/service/inputsource/message/KeyEvent.pb.h>
#include <aap_protobuf/service/sensorsource/message/SensorBatch.pb.h>
#include <aap_protobuf/service/media/source/message/MicrophoneRequest.pb.h>
#include <aap_protobuf/service/media/source/message/MicrophoneResponse.pb.h>

#include <aasdk/Channel/Promise.hpp>
#include <aasdk/Messenger/ChannelId.hpp>
#include <aasdk/Messenger/Message.hpp>
#include <aasdk/Messenger/MessageId.hpp>
#include <aap_protobuf/service/control/ControlMessageType.pb.h>

#define LOG_TAG "OAL-JniSession"
#define LOGI(...) __android_log_print(ANDROID_LOG_INFO, LOG_TAG, __VA_ARGS__)
#define LOGW(...) __android_log_print(ANDROID_LOG_WARN, LOG_TAG, __VA_ARGS__)
#define LOGE(...) __android_log_print(ANDROID_LOG_ERROR, LOG_TAG, __VA_ARGS__)

// Hex-dump helper for raw protobuf bytes
static std::string hexDump(const uint8_t* data, size_t len, size_t maxBytes = 512) {
    std::ostringstream ss;
    size_t cap = (len < maxBytes) ? len : maxBytes;
    for (size_t i = 0; i < cap; ++i) {
        char buf[4];
        snprintf(buf, sizeof(buf), "%02x", data[i]);
        ss << buf;
        if (i + 1 < cap) ss << ' ';
    }
    if (len > maxBytes) ss << " ...(" << len << " total)";
    return ss.str();
}

static std::string hexCompact(const uint8_t* data, size_t len) {
    static constexpr char digits[] = "0123456789abcdef";
    std::string result(len * 2, '0');
    for (size_t i = 0; i < len; ++i) {
        result[i * 2] = digits[(data[i] >> 4) & 0x0f];
        result[i * 2 + 1] = digits[data[i] & 0x0f];
    }
    return result;
}


// Log raw bytes + unknown fields for any protobuf message
template<typename T>
static void logProtoRaw(const char* label, const T& msg) {
    std::string raw;
    msg.SerializeToString(&raw);
    if (raw.size() > 0) {
        LOGI("%s RAW (%zu bytes): %s", label, raw.size(),
             hexDump(reinterpret_cast<const uint8_t*>(raw.data()), raw.size()).c_str());
    }
    const auto& uf = msg.unknown_fields();
    if (uf.field_count() > 0) {
        LOGI("%s has %d UNKNOWN fields", label, uf.field_count());
        for (int i = 0; i < uf.field_count(); ++i) {
            const auto& f = uf.field(i);
            switch (f.type()) {
                case google::protobuf::UnknownField::TYPE_VARINT:
                    LOGI("  %s UNKNOWN #%d varint=%llu", label, f.number(), (unsigned long long)f.varint());
                    break;
                case google::protobuf::UnknownField::TYPE_FIXED32: {
                    auto v = f.fixed32();
                    float fv; memcpy(&fv, &v, sizeof(fv));
                    LOGI("  %s UNKNOWN #%d fixed32=%u (float=%f)", label, f.number(), v, fv);
                    break;
                }
                case google::protobuf::UnknownField::TYPE_FIXED64:
                    LOGI("  %s UNKNOWN #%d fixed64=%llu", label, f.number(), (unsigned long long)f.fixed64());
                    break;
                case google::protobuf::UnknownField::TYPE_LENGTH_DELIMITED: {
                    const auto& ld = f.length_delimited();
                    LOGI("  %s UNKNOWN #%d bytes(%zu): %s", label, f.number(), ld.size(),
                         hexDump(reinterpret_cast<const uint8_t*>(ld.data()), ld.size()).c_str());
                    break;
                }
                default:
                    LOGI("  %s UNKNOWN #%d type=%d", label, f.number(), f.type());
                    break;
            }
        }
    }
}

namespace openautolink::jni {

// ============================================================================
// Lifecycle
// ============================================================================

JniSession::JniSession(JavaVM* jvm)
    : jvm_(jvm)
{
    ioService_ = std::make_unique<boost::asio::io_service>();
    ioWork_ = std::make_unique<boost::asio::io_service::work>(*ioService_);
    strand_ = std::make_unique<boost::asio::io_service::strand>(*ioService_);
    ioThread_ = std::thread(&JniSession::ioServiceThreadFunc, this);
    ioThreadId_ = ioThread_.get_id();
    LOGI("JniSession created");
}

JniSession::~JniSession()
{
    stop();
    strand_.reset();
    LOGI("JniSession destroyed");
}

void JniSession::ioServiceThreadFunc()
{
    LOGI("io_service thread started");
    ioService_->run();
    LOGI("io_service thread exiting");
}

// ============================================================================
// JNI helpers
// ============================================================================

JNIEnv* JniSession::getEnv(bool& attached)
{
    JNIEnv* env = nullptr;
    attached = false;
    jint result = jvm_->GetEnv(reinterpret_cast<void**>(&env), JNI_VERSION_1_6);
    if (result == JNI_EDETACHED) {
        jvm_->AttachCurrentThread(&env, nullptr);
        attached = true;
    }
    return env;
}

void JniSession::releaseEnv(bool attached)
{
    if (attached) jvm_->DetachCurrentThread();
}

void JniSession::callVoidCallback(jmethodID method)
{
    if (!callbackRef_ || !method) return;
    bool attached;
    JNIEnv* env = getEnv(attached);
    if (env) env->CallVoidMethod(callbackRef_, method);
    releaseEnv(attached);
}

// ============================================================================
// start() Ã¢â‚¬â€ build the aasdk pipeline
// ============================================================================

void JniSession::beginStart()
{
    std::lock_guard<std::mutex> lock(stopMutex_);
    if (stopped_ || startAdmitted_) {
        throw std::logic_error("Native session is stopped or already started");
    }
    startAdmitted_ = true;
    starting_ = true;
    startingThread_ = std::this_thread::get_id();
}

void JniSession::finishStart()
{
    std::lock_guard<std::mutex> lock(stopMutex_);
    starting_ = false;
    stopCv_.notify_all();
}

void JniSession::start(JNIEnv* env, jobject transportPipe, jobject callback, jobject sdrConfig)
{
    beginStart();
    struct StartCompletion {
        JniSession* session;
        ~StartCompletion() { session->finishStart(); }
    } completion{this};
    energyModelDiagMask_ = 0;

    // Create global refs
    callbackRef_ = env->NewGlobalRef(callback);
    jobject transportRef = env->NewGlobalRef(transportPipe);

    // Cache callback method IDs
    jclass cbClass = env->GetObjectClass(callback);
    cbMethods_.onProtocolPong = env->GetMethodID(cbClass, "onProtocolPong", "()V");
    cbMethods_.onSessionStarted = env->GetMethodID(cbClass, "onSessionStarted", "()V");
    cbMethods_.onSessionStopped = env->GetMethodID(cbClass, "onSessionStopped", "(Ljava/lang/String;)V");
    cbMethods_.onVideoFrame = env->GetMethodID(cbClass, "onVideoFrame", "([BJIII)V");
    cbMethods_.onVideoCodecConfigured = env->GetMethodID(cbClass, "onVideoCodecConfigured", "(I)V");
    cbMethods_.onVideoGeometrySelected = env->GetMethodID(cbClass, "onVideoGeometrySelected", "(IIJ)V");
    cbMethods_.onSecondaryVideoState = env->GetMethodID(cbClass, "onSecondaryVideoState", "(IJIIIZ)V");
    if (env->ExceptionCheck()) env->ExceptionClear();
    cbMethods_.onSecondaryVideoFrame = env->GetMethodID(cbClass, "onSecondaryVideoFrame", "(I[BJJI)V");
    if (env->ExceptionCheck()) env->ExceptionClear();
    cbMethods_.onClusterVideoState = env->GetMethodID(cbClass, "onClusterVideoState", "(JIIIZ)V");
    cbMethods_.onClusterVideoFrame = env->GetMethodID(cbClass, "onClusterVideoFrame", "([BJJI)V");
    cbMethods_.onAudioFrame = env->GetMethodID(cbClass, "onAudioFrame", "([BIII)V");
    cbMethods_.onAudioStart = env->GetMethodID(cbClass, "onAudioStart", "(III)V");
    cbMethods_.onAudioStop = env->GetMethodID(cbClass, "onAudioStop", "(I)V");
    cbMethods_.onMicRequest = env->GetMethodID(cbClass, "onMicRequest", "(Z)V");
    cbMethods_.onNavigationStatus = env->GetMethodID(cbClass, "onNavigationStatus", "(I)V");
    cbMethods_.onNavigationTurn = env->GetMethodID(cbClass, "onNavigationTurn",
        "(Ljava/lang/String;Ljava/lang/String;[B)V");
    cbMethods_.onNavigationDistance = env->GetMethodID(cbClass, "onNavigationDistance",
        "(IILjava/lang/String;Ljava/lang/String;)V");
    cbMethods_.onNavigationFullState = env->GetMethodID(cbClass, "onNavigationFullState",
        "(Ljava/lang/String;Ljava/lang/String;[BIILjava/lang/String;Ljava/lang/String;"
        "Ljava/lang/String;Ljava/lang/String;I"
        "Ljava/lang/String;Ljava/lang/String;Ljava/lang/String;JILjava/lang/String;Ljava/lang/String;)V");
    cbMethods_.onVehicleEnergyForecast = env->GetMethodID(cbClass, "onVehicleEnergyForecast", "(IIIIIIIIII)V");
    cbMethods_.onMediaMetadata = env->GetMethodID(cbClass, "onMediaMetadata",
        "(Ljava/lang/String;Ljava/lang/String;Ljava/lang/String;[B)V");
    cbMethods_.onMediaPlayback = env->GetMethodID(cbClass, "onMediaPlayback", "(IJ)V");
    cbMethods_.onPhoneStatus = env->GetMethodID(cbClass, "onPhoneStatus", "(II)V");
    cbMethods_.onPhoneBattery = env->GetMethodID(cbClass, "onPhoneBattery", "(IZ)V");
    cbMethods_.onVoiceSession = env->GetMethodID(cbClass, "onVoiceSession", "(Z)V");
    cbMethods_.onAudioFocusRequest = env->GetMethodID(cbClass, "onAudioFocusRequest", "(I)V");
    cbMethods_.onError = env->GetMethodID(cbClass, "onError", "(Ljava/lang/String;)V");
    cbMethods_.onNativeLog = env->GetMethodID(cbClass, "onNativeLog", "(ILjava/lang/String;Ljava/lang/String;)V");
    cbMethods_.onSensorSubscribed = env->GetMethodID(cbClass, "onSensorSubscribed", "(I)V");
    env->DeleteLocalRef(cbClass);

    // Read SDR config from Kotlin
    jclass sdrClass = env->GetObjectClass(sdrConfig);
    sdrConfig_.videoWidth = env->GetIntField(sdrConfig, env->GetFieldID(sdrClass, "videoWidth", "I"));
    sdrConfig_.videoHeight = env->GetIntField(sdrConfig, env->GetFieldID(sdrClass, "videoHeight", "I"));
    sdrConfig_.videoFps = env->GetIntField(sdrConfig, env->GetFieldID(sdrClass, "videoFps", "I"));
    sdrConfig_.videoDpi = env->GetIntField(sdrConfig, env->GetFieldID(sdrClass, "videoDpi", "I"));
    sdrConfig_.marginWidth = env->GetIntField(sdrConfig, env->GetFieldID(sdrClass, "marginWidth", "I"));
    sdrConfig_.marginHeight = env->GetIntField(sdrConfig, env->GetFieldID(sdrClass, "marginHeight", "I"));
    sdrConfig_.pixelAspectE4 = env->GetIntField(sdrConfig, env->GetFieldID(sdrClass, "pixelAspectE4", "I"));
    sdrConfig_.driverPosition = env->GetIntField(sdrConfig, env->GetFieldID(sdrClass, "driverPosition", "I"));

    // Read string fields
    auto readString = [&](const char* field) -> std::string {
        jfieldID fid = env->GetFieldID(sdrClass, field, "Ljava/lang/String;");
        auto jstr = static_cast<jstring>(env->GetObjectField(sdrConfig, fid));
        if (!jstr) return "";
        const char* chars = env->GetStringUTFChars(jstr, nullptr);
        std::string result(chars);
        env->ReleaseStringUTFChars(jstr, chars);
        env->DeleteLocalRef(jstr);
        return result;
    };
    sdrConfig_.btMac = readString("btMacAddress");
    sdrConfig_.vehicleMake = readString("vehicleMake");
    sdrConfig_.vehicleModel = readString("vehicleModel");
    sdrConfig_.vehicleYear = readString("vehicleYear");
    sdrConfig_.hideClock = env->GetBooleanField(sdrConfig, env->GetFieldID(sdrClass, "hideClock", "Z"));
    sdrConfig_.hideSignal = env->GetBooleanField(sdrConfig, env->GetFieldID(sdrClass, "hideSignal", "Z"));
    sdrConfig_.hideBattery = env->GetBooleanField(sdrConfig, env->GetFieldID(sdrClass, "hideBattery", "Z"));
    sdrConfig_.gpsForwarding = env->GetBooleanField(sdrConfig, env->GetFieldID(sdrClass, "gpsForwarding", "Z"));
    sdrConfig_.autoNegotiate = env->GetBooleanField(sdrConfig, env->GetFieldID(sdrClass, "autoNegotiate", "Z"));
    sdrConfig_.videoCodec = readString("videoCodec");
    sdrConfig_.requestedGalMajor = env->GetIntField(
        sdrConfig, env->GetFieldID(sdrClass, "requestedGalMajor", "I"));
    sdrConfig_.requestedGalMinor = env->GetIntField(
        sdrConfig, env->GetFieldID(sdrClass, "requestedGalMinor", "I"));
    sdrConfig_.mediaSetupMaxUnacked = env->GetIntField(
        sdrConfig, env->GetFieldID(sdrClass, "mediaSetupMaxUnacked", "I"));
    sdrConfig_.sendAudioAcks = env->GetBooleanField(
        sdrConfig, env->GetFieldID(sdrClass, "sendAudioAcks", "Z")) != JNI_FALSE;
    sdrConfig_.requireMinimumCompatibleResponse = env->GetBooleanField(
        sdrConfig, env->GetFieldID(sdrClass, "requireMinimumCompatibleResponse", "Z")) != JNI_FALSE;
    sdrConfig_.modernDisplayPolicy = env->GetBooleanField(
        sdrConfig, env->GetFieldID(sdrClass, "modernDisplayPolicy", "Z")) != JNI_FALSE;
    sdrConfig_.singleVideoCodecFamily = env->GetBooleanField(
        sdrConfig, env->GetFieldID(sdrClass, "singleVideoCodecFamily", "Z")) != JNI_FALSE;
    sdrConfig_.useActiveMediaSessionIds = env->GetBooleanField(
        sdrConfig, env->GetFieldID(sdrClass, "useActiveMediaSessionIds", "Z")) != JNI_FALSE;
    sdrConfig_.hevcKeyframeIntervalSeconds = env->GetIntField(
        sdrConfig, env->GetFieldID(sdrClass, "hevcKeyframeIntervalSeconds", "I"));
    sdrConfig_.realDensity = env->GetIntField(sdrConfig, env->GetFieldID(sdrClass, "realDensity", "I"));
    sdrConfig_.safeAreaTop = env->GetIntField(sdrConfig, env->GetFieldID(sdrClass, "safeAreaTop", "I"));
    sdrConfig_.safeAreaBottom = env->GetIntField(sdrConfig, env->GetFieldID(sdrClass, "safeAreaBottom", "I"));
    sdrConfig_.safeAreaLeft = env->GetIntField(sdrConfig, env->GetFieldID(sdrClass, "safeAreaLeft", "I"));
    sdrConfig_.safeAreaRight = env->GetIntField(sdrConfig, env->GetFieldID(sdrClass, "safeAreaRight", "I"));
    sdrConfig_.targetLayoutWidthDp = env->GetIntField(sdrConfig, env->GetFieldID(sdrClass, "targetLayoutWidthDp", "I"));
    sdrConfig_.viewingDistanceMm = env->GetIntField(sdrConfig, env->GetFieldID(sdrClass, "viewingDistanceMm", "I"));
    sdrConfig_.decoderAdditionalDepth = env->GetIntField(sdrConfig, env->GetFieldID(sdrClass, "decoderAdditionalDepth", "I"));
    sdrConfig_.panelWidth = env->GetIntField(sdrConfig, env->GetFieldID(sdrClass, "panelWidth", "I"));
    sdrConfig_.panelHeight = env->GetIntField(sdrConfig, env->GetFieldID(sdrClass, "panelHeight", "I"));
    sdrConfig_.autoMargins = env->GetBooleanField(sdrConfig, env->GetFieldID(sdrClass, "autoMargins", "Z")) != JNI_FALSE;
    // Copy and validate the COMPLETE optional set before constructing the pipeline.
    sdrConfig_.clusterOffer.reset();
    sdrConfig_.secondaryOffers.clear();
    bool optionalOk = true;
    auto readOffer = [&](jobject object, bool secondary) {
        ClusterVideoOffer value;
        if (!object) { optionalOk=false; return value; }
        jclass cls=env->GetObjectClass(object);
        auto read=[&](const char* name) {
            if(!optionalOk || !cls)return 0;
            const auto field=env->GetFieldID(cls,name,"I");
            if(!field || env->ExceptionCheck()){env->ExceptionClear();optionalOk=false;return 0;}
            return static_cast<int>(env->GetIntField(object,field));
        };
        if(secondary){value.channelId=read("channelId");value.protocolDisplayId=read("protocolDisplayId");value.displayType=read("displayType");value.realDensity=read("realDensity");
            value.codedWidth=read("codedWidth");value.codedHeight=read("codedHeight");value.codecType=read("codecType");}
        value.density=read("density");
        value.cropLeft=read("cropLeft");value.cropTop=read("cropTop");
        value.cropRight=read("cropRight");value.cropBottom=read("cropBottom");
        value.safeLeft=read("safeLeft");value.safeTop=read("safeTop");
        value.safeRight=read("safeRight");value.safeBottom=read("safeBottom");
        value.stableLeft=read("stableLeft");value.stableTop=read("stableTop");
        value.stableRight=read("stableRight");value.stableBottom=read("stableBottom");
        if(cls)env->DeleteLocalRef(cls);
        if(env->ExceptionCheck()){env->ExceptionClear();optionalOk=false;}
        return value;
    };
    const auto offersField=env->GetFieldID(sdrClass,"secondaryOffers",
        "[Lcom/openautolink/app/transport/aasdk/AasdkSecondaryVideoOffer;");
    if(env->ExceptionCheck()){env->ExceptionClear();optionalOk=false;}
    auto offers=offersField?static_cast<jobjectArray>(env->GetObjectField(sdrConfig,offersField)):nullptr;
    const auto offerCount=offers?env->GetArrayLength(offers):0;
    if(offerCount>8)optionalOk=false;
    if(offerCount>0){
        if(!cbMethods_.onSecondaryVideoState || !cbMethods_.onSecondaryVideoFrame)optionalOk=false;
        for(jsize i=0;optionalOk && i<offerCount;++i){
            jobject object=env->GetObjectArrayElement(offers,i);
            sdrConfig_.secondaryOffers.push_back(readOffer(object,true));
            if(object)env->DeleteLocalRef(object);
        }
    }else if(optionalOk){
        const auto field=env->GetFieldID(sdrClass,"clusterOffer","Lcom/openautolink/app/transport/aasdk/AasdkClusterVideoOffer;");
        if(!field || env->ExceptionCheck()){env->ExceptionClear();optionalOk=false;}
        jobject object=field?env->GetObjectField(sdrConfig,field):nullptr;
        if(object){sdrConfig_.secondaryOffers.push_back(readOffer(object,false));env->DeleteLocalRef(object);}
    }
    if(offers)env->DeleteLocalRef(offers);
    if(env->ExceptionCheck()){env->ExceptionClear();optionalOk=false;}
    if(!optionalOk || !validSecondaryVideoOffers(sdrConfig_.secondaryOffers)){
        sdrConfig_.secondaryOffers.clear();
        nativeDiag(2,"secondary-video","Invalid optional offer ABI/set; retaining primary AA only");
    }

    // Read int arrays: fuelTypes and evConnectorTypes
    auto readIntArray = [&](const char* field) -> std::vector<int> {
        jfieldID fid = env->GetFieldID(sdrClass, field, "[I");
        auto jarr = static_cast<jintArray>(env->GetObjectField(sdrConfig, fid));
        if (!jarr) return {};
        jsize len = env->GetArrayLength(jarr);
        std::vector<int> result(len);
        env->GetIntArrayRegion(jarr, 0, len, result.data());
        env->DeleteLocalRef(jarr);
        return result;
    };
    sdrConfig_.fuelTypes = readIntArray("fuelTypes");
    sdrConfig_.evConnectorTypes = readIntArray("evConnectorTypes");

    env->DeleteLocalRef(sdrClass);

    const int requestedMajor = sdrConfig_.requestedGalMajor;
    const int requestedMinor = sdrConfig_.requestedGalMinor;
    requestedGalMajor_.store(requestedMajor);
    requestedGalMinor_.store(requestedMinor);
    const int expectedGop = expectedHevcGopFrames();
    LOGI("GAL policy: requested=%d.%d modernDisplay=%d singleCodec=%d maxUnacked=%d "
         "audioAcks=%d activeSessionIds=%d expectedHevcGopFrames=%d",
         requestedMajor, requestedMinor, sdrConfig_.modernDisplayPolicy ? 1 : 0,
         sdrConfig_.singleVideoCodecFamily ? 1 : 0, mediaSetupMaxUnacked(),
         shouldSendAudioAcks() ? 1 : 0, sdrConfig_.useActiveMediaSessionIds ? 1 : 0,
         expectedGop);
    nativeDiag(1, "gal", "GAL policy: requested=" + std::to_string(requestedMajor) +
               "." + std::to_string(requestedMinor) +
               " modernDisplay=" + (sdrConfig_.modernDisplayPolicy ? "true" : "false") +
               " singleCodec=" + (sdrConfig_.singleVideoCodecFamily ? "true" : "false") +
               " maxUnacked=" + std::to_string(mediaSetupMaxUnacked()) +
               " audioAcks=" + (shouldSendAudioAcks() ? "true" : "false") +
               " activeSessionIds=" + (sdrConfig_.useActiveMediaSessionIds ? "true" : "false") +
               " expectedHevcGopFrames=" + std::to_string(expectedGop));

    LOGI("Starting session: video=%dx%d@%dfps dpi=%d realDpi=%d pixelAspect=%d marginW=%d marginH=%d viewDistMm=%d decAddDepth=%d autoNeg=%d codec=%s targetLayoutDp=%d",
         sdrConfig_.videoWidth, sdrConfig_.videoHeight,
         sdrConfig_.videoFps, sdrConfig_.videoDpi, sdrConfig_.realDensity,
         sdrConfig_.pixelAspectE4, sdrConfig_.marginWidth, sdrConfig_.marginHeight,
         sdrConfig_.viewingDistanceMm, sdrConfig_.decoderAdditionalDepth,
         sdrConfig_.autoNegotiate, sdrConfig_.videoCodec.c_str(),
         sdrConfig_.targetLayoutWidthDp);
    if (sdrConfig_.safeAreaTop > 0 || sdrConfig_.safeAreaBottom > 0 ||
        sdrConfig_.safeAreaLeft > 0 || sdrConfig_.safeAreaRight > 0) {
        LOGI("Safe area insets: top=%d bottom=%d left=%d right=%d",
             sdrConfig_.safeAreaTop, sdrConfig_.safeAreaBottom,
             sdrConfig_.safeAreaLeft, sdrConfig_.safeAreaRight);
    }

    // Create JNI transport from the TCP stream pipe (Kotlin side)
    transport_ = std::make_shared<JniTransport>(*ioService_, jvm_, transportRef);
    rawTransport_ = transport_;

    // Build aasdk pipeline on the io_service thread
    ioService_->post([this, self = shared_from_this()]() {
        if (stopped_) return;
        // 1. SSL + Cryptor
        LOGI("Creating SSL cryptor...");
        auto sslWrapper = std::make_shared<aasdk::transport::SSLWrapper>();
        cryptor_ = std::make_shared<aasdk::messenger::Cryptor>(sslWrapper);
        try {
            cryptor_->init();
            LOGI("Cryptor initialized OK (connect mode)");
        } catch (const std::exception& e) {
            LOGE("Cryptor init FAILED: %s", e.what());
            if (cbMethods_.onError && callbackRef_) {
                bool attached;
                JNIEnv* env = getEnv(attached);
                if (env) {
                    jstring msg = env->NewStringUTF(e.what());
                    env->CallVoidMethod(callbackRef_, cbMethods_.onError, msg);
                    env->DeleteLocalRef(msg);
                }
                releaseEnv(attached);
            }
            return;
        }

        // 2. Messenger
        LOGI("Creating messenger...");
        auto inStream = std::make_shared<aasdk::messenger::MessageInStream>(
            *ioService_, rawTransport_, cryptor_);
        auto outStream = std::make_shared<aasdk::messenger::MessageOutStream>(
            *ioService_, rawTransport_, cryptor_);
        auto messenger = std::make_shared<aasdk::messenger::Messenger>(
            *ioService_, inStream, outStream);
        {
            std::lock_guard<std::mutex> lock(stopMutex_);
            if (stopped_) return; // No pipeline publication after close election.
            messenger_ = std::move(messenger);
        }

        // 3. Control channel
        controlChannel_ = std::make_shared<aasdk::channel::control::ControlServiceChannel>(
            *strand_, messenger_);

        // 4. Service channels (created now, started after SDR)
        // Video uses channel ID 2 (MEDIA_SINK) matching Java implementation
        videoChannel_ = std::make_shared<aasdk::channel::mediasink::video::VideoMediaSinkService>(
            *strand_, messenger_, aasdk::messenger::ChannelId::MEDIA_SINK);
        const auto inputIds=secondaryInputChannels(sdrConfig_.secondaryOffers);
        size_t inputIndex=0;
        for (const auto& offer : sdrConfig_.secondaryOffers) {
            try {
                optionalVideos_[offer.channelId].input=std::make_shared<SecondaryInputAssociation>(
                    *strand_, messenger_, inputIds.at(inputIndex++), [this](const std::string& fields){
                        const auto line="OPTIONAL_AA_V1 "+fields;
                        LOGI("%s",line.c_str());nativeDiag(1,"secondary-input",line);
                    });
                optionalVideos_[offer.channelId].channel = std::make_shared<aasdk::channel::mediasink::video::VideoMediaSinkService>(
                    *strand_, std::make_shared<ClusterLengthCheckedMessenger>(*strand_, messenger_),
                    static_cast<aasdk::messenger::ChannelId>(offer.channelId));
            } catch (const std::exception& e) {
                nativeDiag(2,"secondary-video",e.what());
                optionalVideos_.clear();sdrConfig_.secondaryOffers.clear();break;
            }
        }
        mediaAudioChannel_ = std::make_shared<aasdk::channel::mediasink::audio::channel::MediaAudioChannel>(
            *strand_, messenger_);
        guidanceAudioChannel_ = std::make_shared<aasdk::channel::mediasink::audio::channel::GuidanceAudioChannel>(
            *strand_, messenger_);
        systemAudioChannel_ = std::make_shared<aasdk::channel::mediasink::audio::channel::SystemAudioChannel>(
            *strand_, messenger_);
        // NOTE: TelephonyAudioChannel intentionally not created — phone-side
        // AA's CAR.AUDIO.AFM explicitly refuses focus events for phone calls,
        // and the obfuscated C0000a.m5F mapper crashes on AUDIO_STREAM_TELEPHONY.
        // See docs/aa-undocumented-features.md.
        inputChannel_ = std::make_shared<aasdk::channel::inputsource::InputSourceService>(
            *strand_, messenger_);
        sensorChannel_ = std::make_shared<aasdk::channel::sensorsource::SensorSourceService>(
            *strand_, messenger_);

        micChannel_ = std::make_shared<aasdk::channel::mediasource::MediaSourceService>(
            *strand_, messenger_, aasdk::messenger::ChannelId::MEDIA_SOURCE_MICROPHONE);

        // Nav/media/phone status channels
        navChannel_ = std::make_shared<aasdk::channel::navigationstatus::NavigationStatusService>(
            *strand_, messenger_);
        mediaStatusChannel_ = std::make_shared<aasdk::channel::mediaplaybackstatus::MediaPlaybackStatusService>(
            *strand_, messenger_);
        phoneStatusChannel_ = std::make_shared<aasdk::channel::phonestatus::PhoneStatusService>(
            *strand_, messenger_);

        // Bluetooth channel (only if BT MAC configured)
        if (!sdrConfig_.btMac.empty()) {
            bluetoothChannel_ = std::make_shared<aasdk::channel::bluetooth::BluetoothService>(
                *strand_, messenger_);
        }

        // 5. Initiate version exchange. Legacy mode preserves 1.7; the
        // default-off experimental toggle requests 6.0 to activate Gearhead's
        // modern media envelopes and short HEVC keyframe policy.
        const uint16_t requestedMajor = static_cast<uint16_t>(requestedGalMajor_.load());
        const uint16_t requestedMinor = static_cast<uint16_t>(requestedGalMinor_.load());
        LOGI("Sending version request (v%d.%d)...", requestedMajor, requestedMinor);
        {
            auto message = std::make_shared<aasdk::messenger::Message>(
                aasdk::messenger::ChannelId::CONTROL,
                aasdk::messenger::EncryptionType::PLAIN,
                aasdk::messenger::MessageType::SPECIFIC);
            message->insertPayload(
                aasdk::messenger::MessageId(
                    aap_protobuf::service::control::message::ControlMessageType::MESSAGE_VERSION_REQUEST).getData());
            aasdk::common::Data versionBuffer(4, 0);
            versionBuffer[0] = (requestedMajor >> 8) & 0xFF;
            versionBuffer[1] = requestedMajor & 0xFF;
            versionBuffer[2] = (requestedMinor >> 8) & 0xFF;
            versionBuffer[3] = requestedMinor & 0xFF;
            message->insertPayload(versionBuffer);
            auto promise = aasdk::channel::SendPromise::defer(*strand_);
            promise->then([]() {},
                [this](const auto& e) { this->onChannelError(e); });
            controlChannel_->send(std::move(message), std::move(promise));
        }
        controlChannel_->receive(shared_from_this());
    });

    // Handshake watchdog: if streaming_ hasn't gone true within 15s of TCP up,
    // the phone-side proxy is stuck (AA app dead, gearhead handshake hung, etc.).
    // Abort so Kotlin's auto-reconnect tears down and tries again.
    {
        auto watchdog = std::make_shared<boost::asio::deadline_timer>(
            *ioService_, boost::posix_time::seconds(15));
        watchdog->async_wait([this, watchdog, self = shared_from_this()]
                             (const boost::system::error_code& ec) {
            if (ec || stopped_ || aborted_) return;
            if (!streaming_) {
                triggerAbort("handshake timeout (15s, no SSL/version response)");
            }
        });
    }
}

// ============================================================================
// shutdownGracefully()
//
// Sends the protocol ByeBye (ShutdownRequest) before tearing down, so the phone
// is TOLD the head unit is going away instead of discovering it when its ~9s
// ping watchdog fires. That silent disappearance is what makes the reconnect
// after ignition-off slow and messy on the phone side.
//
// Threading mirrors onByeByeRequest()/onVideoFocusRequest(): stop() joins
// ioThread_, so it must never run on that thread. The send promise resolves on
// the io thread, hence the detached workers below.
// ============================================================================

void JniSession::shutdownGracefully(const std::string& reason, int timeoutMs)
{
    auto self = shared_from_this();
    ioService_->post([self, reason, timeoutMs] {
        if (!self->stopped_) self->shutdownGracefullyOnIo(reason, timeoutMs);
    });
}

void JniSession::shutdownGracefullyOnIo(const std::string& reason, int timeoutMs)
{
    // Only meaningful while a session is actually up; otherwise just tear down.
    if (!controlChannel_ || !strand_ || !messenger_) {
        nativeDiag(2, "session", "shutdownGracefully: no live session, plain stop reason=" + reason);
        setStopReason(reason);
        requestStop();
        return;
    }

    // Guard against a second caller racing in (e.g. ignition-off and user exit
    // arriving together) and double-sending / double-stopping.
    bool expected = false;
    if (!byeByeSent_.compare_exchange_strong(expected, true)) {
        nativeDiag(2, "session", "shutdownGracefully: ByeBye already in flight, ignoring " + reason);
        return;
    }

    setStopReason(reason);
    nativeDiag(1, "session", "shutdownGracefully: sending ByeBye reason=" + reason +
                             " timeout=" + std::to_string(timeoutMs) + "ms");

    auto self = shared_from_this();
    auto done = std::make_shared<std::atomic<bool>>(false);

    // Watchdog: if the phone never acknowledges (or the write stalls on a link
    // that is already half-dead), tear down anyway. The head unit may be only
    // seconds from losing power, so this must be bounded and must never block.
    gracefulWatchdog_ = std::thread([self, done, timeoutMs]() {
        auto deadline = std::chrono::steady_clock::now() + std::chrono::milliseconds(timeoutMs);
        while (std::chrono::steady_clock::now() < deadline) {
            if (done->load() || self->stopped_) return;  // promise path already handled it
            std::this_thread::sleep_for(std::chrono::milliseconds(10));
        }
        if (!done->exchange(true)) {
            LOGW("ByeBye not acknowledged within %dms - stopping anyway", timeoutMs);
            self->requestStop();
        }
    });

    aap_protobuf::service::control::message::ByeByeRequest request;
    // ByeByeReason has no VEHICLE_SHUTDOWN member (USER_SELECTION, DEVICE_SWITCH,
    // NOT_SUPPORTED, NOT_CURRENTLY_SUPPORTED, PROBE_SUPPORTED). USER_SELECTION is
    // the closest honest fit for "this head unit is going away deliberately" and
    // is already handled by gearhead as a clean teardown.
    request.set_reason(aap_protobuf::service::control::message::USER_SELECTION);

    auto promise = aasdk::channel::SendPromise::defer(*strand_);
    promise->then(
        [self, done]() {
            if (!done->exchange(true)) {
                LOGI("ByeBye sent - tearing down");
                self->requestStop();
            }
        },
        [self, done](const aasdk::error::Error& e) {
            if (!done->exchange(true)) {
                LOGW("ByeBye send failed (%s) - tearing down anyway", e.what());
                self->requestStop();
            }
        });
    controlChannel_->sendShutdownRequest(request, std::move(promise));
}

// ============================================================================
// stop()
// ============================================================================

void JniSession::stop()
{
    {
        std::unique_lock<std::mutex> lock(stopMutex_);
        // Completed retirement outranks identities from a joined generation.
        if (closed_) {
            lock.unlock();
            joinStopWorker();
            return;
        }
        if (std::this_thread::get_id() == ioThreadId_) {
            lock.unlock();
            requestStop();
            throw std::logic_error("IO stop requested; join must be awaited off IO");
        }
        if (closing_ && closingThread_ == std::this_thread::get_id()) {
            throw std::logic_error("Reentrant stop cannot acknowledge its own teardown");
        }
        stopped_ = true; // Revoke admission before waiting for admitted setup.
        if (starting_ && startingThread_ == std::this_thread::get_id()) {
            throw std::logic_error("Start callback cannot await its own setup");
        }
        stopCv_.wait(lock, [this] { return !closing_ && !starting_; });
        if (closeFailure_) std::rethrow_exception(closeFailure_);
        if (closed_) {
            lock.unlock();
            joinStopWorker();
            return;
        }
        closing_ = true;
        closingThread_ = std::this_thread::get_id();
        stopped_ = true;
    }
    try {
    LOGI("Stopping session");
    // (D) Deep-sleep black-video investigation: we tear down by closing the
    // TCP socket WITHOUT sending a ByeBye to the phone (despite the header
    // comment). The phone only discovers the drop as an I/O error. Log it so
    // the diagnostic trace marks the exact teardown moment and its reason.
    // No Java callbacks before IO joins: an IO callback may be requesting stop.
    streaming_ = false;

    // start() has finished publishing transport_; messenger_ can still be
    // installed by IO, so snapshot it under its short publication mutex.
    decltype(messenger_) messenger;
    {
        std::lock_guard<std::mutex> lock(stopMutex_);
        messenger = messenger_;
    }
    if (transport_) transport_->stop();
    if (messenger) messenger->stop();

    ioWork_.reset();
    ioService_->stop();
    if (ioThread_.joinable()) ioThread_.join();
    if (gracefulWatchdog_.joinable()) gracefulWatchdog_.join();
    // IO has retired: revoke the optional owner before releasing Java callbacks.
    for (auto& entry : optionalVideos_) {
        if(entry.second.handler) entry.second.handler->stop();
        if(entry.second.input) entry.second.input->stop();
    }

    // Notify Kotlin (only if onSessionStopped hasn't already been fired by triggerAbort)
    if (callbackRef_) {
        bool attached;
        JNIEnv* env = getEnv(attached);
        if (env) {
            if (!sessionStoppedFired_.exchange(true) && cbMethods_.onSessionStopped) {
                jstring reason = env->NewStringUTF(stopReason_.c_str());
                if (reason && !env->ExceptionCheck()) {
                    env->CallVoidMethod(callbackRef_, cbMethods_.onSessionStopped, reason);
                }
                if (reason) env->DeleteLocalRef(reason);
            }
            env->DeleteGlobalRef(callbackRef_);
            callbackRef_ = nullptr;
            const bool failed = env->ExceptionCheck();
            if (failed) env->ExceptionClear();
            releaseEnv(attached);
            if (failed) throw std::runtime_error("Session stopped callback threw");
        } else {
            releaseEnv(attached);
            throw std::runtime_error("Cannot release session callback global reference");
        }
    }
    transport_.reset();
    } catch (...) {
        std::lock_guard<std::mutex> lock(stopMutex_);
        closeFailure_ = std::current_exception();
        closing_ = false;
        stopCv_.notify_all();
        throw;
    }
    {
        std::lock_guard<std::mutex> lock(stopMutex_);
        closed_ = true; // Only after transport close, IO join and JNI ref retirement.
        closing_ = false;
        stopCv_.notify_all();
    }
    joinStopWorker();
}

void JniSession::joinStopWorker()
{
    // The request worker can finish teardown, but cannot join itself. External
    // stop callers obtain the full worker receipt before clearing the JNI owner.
    if (inStopWorker_) return;
    std::lock_guard<std::mutex> lock(stopWorkerMutex_);
    if (stopWorker_.joinable()) stopWorker_.join();
}

void JniSession::requestStop() noexcept
{
    try {
        std::lock_guard<std::mutex> workerLock(stopWorkerMutex_);
        {
            std::lock_guard<std::mutex> lock(stopMutex_);
            // An elected closer already owns this request and its completion.
            if (closing_ || closed_ || closeFailure_ || stopWorkerRequested_.exchange(true)) return;
            stopped_ = true;
        }
        auto self = shared_from_this();
        stopWorker_ = std::thread([self] {
            inStopWorker_ = true;
            try { self->stop(); }
            catch (...) { LOGE("Asynchronous native stop failed; owner retained"); }
        });
    } catch (...) {
        std::lock_guard<std::mutex> lock(stopMutex_);
        // Election may race thread construction. Never poison an elected (or
        // completed) closer; without one, retain the scheduling failure.
        if (!closing_ && !closed_ && !closeFailure_) {
            closeFailure_ = std::current_exception();
        }
        stopped_ = true;
        stopCv_.notify_all();
    }
}

void JniSession::setStopReason(const std::string& reason)
{
    std::lock_guard<std::mutex> lock(stopMutex_);
    if (!stopped_) stopReason_ = reason;
}

void JniSession::nativeDiag(int level, const char* tag, const std::string& msg)
{
    if (!cbMethods_.onNativeLog || !callbackRef_) return;
    bool attached;
    JNIEnv* env = getEnv(attached);
    if (env) {
        jstring jtag = env->NewStringUTF(tag);
        jstring jmsg = env->NewStringUTF(msg.c_str());
        env->CallVoidMethod(callbackRef_, cbMethods_.onNativeLog,
                            static_cast<jint>(level), jtag, jmsg);
        env->DeleteLocalRef(jtag);
        env->DeleteLocalRef(jmsg);
    }
    releaseEnv(attached);
}

void JniSession::logEnergyModelDiagOnce(
    uint32_t outcomeBit, int level, const std::string& msg)
{
    // Guard failures originate on JNI callers. Reserve the bit there, but touch
    // callbackRef_ only on IO: stop() joins IO before deleting the global ref.
    const uint32_t previous = energyModelDiagMask_.fetch_or(
        outcomeBit, std::memory_order_relaxed);
    if (previous & outcomeBit) return;
    if (!streaming_) {
        // Before start(), the IO thread already exists but JNI refs are not yet
        // published. Logcat only here; do not race start's callback installation.
        LOGI("%s %s", evdiag::prefix(energyModelSampler_.token(), 0).c_str(), msg.c_str());
        return;
    }
    std::weak_ptr<JniSession> weak = shared_from_this();
    ioService_->post([weak, level, msg] {
        const auto self = weak.lock();
        if (!self || self->stopped_) return;
        self->nativeDiag(level, "vem",
            evdiag::prefix(self->energyModelSampler_.token(), 0) + " " + msg);
    });
}

void JniSession::reportGalStartEnvelope(
    const char* channel,
    const aap_protobuf::service::media::shared::message::Start& indication)
{
    if (!sdrConfig_.modernDisplayPolicy) return;
    const int unknownCount = indication.unknown_fields().field_count();
    const auto bytes = indication.ByteSizeLong();
    const int sessionType = indication.has_session_type() ? indication.session_type() : -1;
    const size_t mediaConfigBytes = indication.has_media_config()
        ? indication.media_config().size() : 0;
    const std::string msg = "GAL " + std::string(channel) +
        " Start envelope: session=" + std::to_string(indication.session_id()) +
        " config_idx=" + std::to_string(indication.configuration_index()) +
        " session_type=" + std::to_string(sessionType) +
        " media_config_bytes=" + std::to_string(mediaConfigBytes) +
        " bytes=" + std::to_string(bytes) +
        " unknown_fields=" + std::to_string(unknownCount);
    LOGI("%s", msg.c_str());
    nativeDiag(1, "gal", msg);

    if (indication.has_media_config()) {
        aap_protobuf::service::media::shared::message::MediaConfig config;
        if (config.ParseFromString(indication.media_config())) {
            nativeDiag(1, "gal", "MediaConfig typed channel=" +
                std::string(channel) + " summary=" +
                config.ShortDebugString().substr(0, 300));
        } else {
            nativeDiag(2, "gal", "MediaConfig typed parse_failed channel=" +
                std::string(channel) + " bytes=" +
                std::to_string(indication.media_config().size()));
        }
    }

    std::string raw;
    indication.SerializeToString(&raw);
    reportGalPayload(channel, "Start",
        reinterpret_cast<const uint8_t*>(raw.data()), raw.size());
}

void JniSession::reportGalRawEnvelope(
    const char* channel,
    const char* envelope,
    const aasdk::common::DataConstBuffer& buffer)
{
    reportGalPayload(channel, envelope, buffer.cdata, buffer.size);
}

void JniSession::reportMediaOptions(
    const char* channel,
    const aasdk::common::DataConstBuffer& buffer)
{
    aap_protobuf::service::media::shared::message::MediaOptions options;
    if (options.ParseFromArray(buffer.cdata, static_cast<int>(buffer.size))) {
        nativeDiag(1, "gal", "MediaOptions typed channel=" +
            std::string(channel) + " summary=" +
            options.ShortDebugString().substr(0, 300));
    } else {
        nativeDiag(2, "gal", "MediaOptions typed parse_failed channel=" +
            std::string(channel) + " bytes=" + std::to_string(buffer.size));
    }
    reportGalRawEnvelope(channel, "MediaOptions", buffer);
}

void JniSession::reportVehicleEnergyForecast(
    const aasdk::common::DataConstBuffer& buffer)
{
    aap_protobuf::service::navigationstatus::VehicleEnergyForecastMessage outer;
    if (outer.ParseFromArray(buffer.cdata, static_cast<int>(buffer.size))) {
        std::string summary = outer.ShortDebugString();
        bool innerParsed = false;
        if (outer.has_vehicle_energy_forecast()) {
            aap_protobuf::service::navigationstatus::VehicleEnergyForecast inner;
            innerParsed = inner.ParseFromString(outer.vehicle_energy_forecast());
            if (innerParsed) {
                summary = inner.ShortDebugString();

                int nextDistance = -1;
                int nextArrivalWh = -1;
                int nextTime = -1;
                // Newer Maps deprecates the two "next stop" fields for this ordered list.
                const auto* firstStop = inner.stop_details_size() > 0 ? &inner.stop_details(0) : nullptr;
                if (inner.has_energy_at_next_stop() || (firstStop && firstStop->has_expected_arrival_energy())) {
                    const auto& next = inner.has_energy_at_next_stop()
                        ? inner.energy_at_next_stop() : firstStop->expected_arrival_energy();
                    nextDistance = next.has_distance_meters() ? next.distance_meters() : -1;
                    nextArrivalWh = next.has_arrival_battery_energy_wh()
                        ? next.arrival_battery_energy_wh() : -1;
                    nextTime = next.has_time_to_arrival_seconds()
                        ? next.time_to_arrival_seconds() : -1;
                }

                int emptyDistance = -1;
                int emptyArrivalWh = -1;
                int emptyTime = -1;
                if (inner.has_distance_to_empty()) {
                    const auto& empty = inner.distance_to_empty();
                    emptyDistance = empty.has_distance_meters() ? empty.distance_meters() : -1;
                    emptyArrivalWh = empty.has_arrival_battery_energy_wh()
                        ? empty.arrival_battery_energy_wh() : -1;
                    emptyTime = empty.has_time_to_arrival_seconds()
                        ? empty.time_to_arrival_seconds() : -1;
                }

                int minimumDepartureWh = -1;
                int maximumPowerW = -1;
                int chargingTime = -1;
                if (inner.has_next_charging_stop() || (firstStop && firstStop->has_charging_info())) {
                    const auto& charging = inner.has_next_charging_stop()
                        ? inner.next_charging_stop() : firstStop->charging_info();
                    minimumDepartureWh = charging.has_min_departure_energy_wh()
                        ? charging.min_departure_energy_wh() : -1;
                    maximumPowerW = charging.has_max_rated_power_watts()
                        ? charging.max_rated_power_watts() : -1;
                    chargingTime = charging.has_estimated_charging_time_seconds()
                        ? charging.estimated_charging_time_seconds() : -1;
                }

                const int quality = inner.has_forecast_quality()
                    ? static_cast<int>(inner.forecast_quality()) : 0;
                if (cbMethods_.onVehicleEnergyForecast && callbackRef_) {
                    bool attached;
                    JNIEnv* env = getEnv(attached);
                    if (env) {
                        env->CallVoidMethod(callbackRef_, cbMethods_.onVehicleEnergyForecast,
                            static_cast<jint>(nextDistance),
                            static_cast<jint>(nextArrivalWh),
                            static_cast<jint>(nextTime),
                            static_cast<jint>(emptyDistance),
                            static_cast<jint>(emptyArrivalWh),
                            static_cast<jint>(emptyTime),
                            static_cast<jint>(quality),
                            static_cast<jint>(minimumDepartureWh),
                            static_cast<jint>(maximumPowerW),
                            static_cast<jint>(chargingTime));
                    }
                    releaseEnv(attached);
                }
            }
        }
        nativeDiag(1, "gal", "VehicleEnergyForecast typed inner_parsed=" +
            std::string(innerParsed ? "true" : "false") + " summary=" +
            summary.substr(0, 300));
    } else {
        nativeDiag(2, "gal", "VehicleEnergyForecast typed parse_failed bytes=" +
            std::to_string(buffer.size));
    }
    reportGalRawEnvelope("navigation", "VehicleEnergyForecast", buffer);
}

void JniSession::reportGalPayload(
    const char* channel,
    const char* envelope,
    const uint8_t* data,
    size_t size)
{
    // DiagnosticLog truncates messages at 500 characters. Compact-hex chunks
    // preserve the complete opaque payload in uploaded logs for later decoding.
    static constexpr size_t GAL_PAYLOAD_CHUNK_BYTES = 128;
    const uint64_t id = galEnvelopeSequence_.fetch_add(1) + 1;
    const size_t totalChunks = std::max<size_t>(1,
        (size + GAL_PAYLOAD_CHUNK_BYTES - 1) / GAL_PAYLOAD_CHUNK_BYTES);

    for (size_t chunk = 0; chunk < totalChunks; ++chunk) {
        const size_t offset = chunk * GAL_PAYLOAD_CHUNK_BYTES;
        const size_t chunkBytes = offset < size
            ? std::min(GAL_PAYLOAD_CHUNK_BYTES, size - offset) : 0;
        const std::string hex = chunkBytes > 0
            ? hexCompact(data + offset, chunkBytes) : std::string();
        const std::string line = "GAL payload id=" + std::to_string(id) +
            " envelope=" + envelope +
            " channel=" + channel +
            " bytes=" + std::to_string(size) +
            " chunk=" + std::to_string(chunk + 1) +
            " total_chunks=" + std::to_string(totalChunks) +
            " offset=" + std::to_string(offset) +
            " hex=" + hex;
        if (line.size() <= 500) {
            LOGI("%s", line.c_str());
            nativeDiag(1, "gal", line);
        } else {
            nativeDiag(3, "gal", "GAL payload chunk formatting overflow id=" +
                std::to_string(id));
        }
    }
}

void JniSession::notifySensorSubscribed(int sensorType)
{
    if (!cbMethods_.onSensorSubscribed || !callbackRef_) return;
    bool attached;
    JNIEnv* env = getEnv(attached);
    if (env) {
        env->CallVoidMethod(callbackRef_, cbMethods_.onSensorSubscribed,
                            static_cast<jint>(sensorType));
    }
    releaseEnv(attached);
}

// ============================================================================
// IControlServiceChannelEventHandler — AA handshake + session control
// ============================================================================

void JniSession::onVersionResponseMalformed(size_t payloadSize)
{
    const std::string reason = "GAL version response malformed: bytes=" +
        std::to_string(payloadSize) + " required=6";
    nativeDiag(3, "gal", reason);
    triggerAbort(reason);
}

void JniSession::onVersionResponse(uint16_t majorCode, uint16_t minorCode,
                                    aap_protobuf::shared::MessageStatus status)
{
    onVersionResponse(majorCode, minorCode, status, aasdk::common::DataConstBuffer());
}

void JniSession::onVersionResponse(uint16_t majorCode, uint16_t minorCode,
                                    aap_protobuf::shared::MessageStatus status,
                                    const aasdk::common::DataConstBuffer& trailingBytes)
{
    LOGI("Version response: %d.%d status=%d trailing=%zu (requested=%d.%d)",
         majorCode, minorCode, static_cast<int>(status), trailingBytes.size,
         requestedGalMajor_.load(), requestedGalMinor_.load());
    nativeDiag(1, "gal", "GAL negotiated: requested=" +
               std::to_string(requestedGalMajor_.load()) + "." +
               std::to_string(requestedGalMinor_.load()) + " response=" +
               std::to_string(majorCode) + "." + std::to_string(minorCode) +
               " status=" + std::to_string(static_cast<int>(status)) +
               " trailing_bytes=" + std::to_string(trailingBytes.size));
    if (trailingBytes.size > 0) {
        reportGalPayload("control", "VersionResponseTrailing",
            trailingBytes.cdata, trailingBytes.size);
    }

    if (!gal::versionResponseIsAccepted(
            sdrConfig_.requireMinimumCompatibleResponse,
            majorCode, minorCode,
            requestedGalMajor_.load(), requestedGalMinor_.load(),
            static_cast<int>(status),
            static_cast<int>(aap_protobuf::shared::STATUS_SUCCESS))) {
        const std::string reason = "GAL version negotiation rejected: requested=" +
            std::to_string(requestedGalMajor_.load()) + "." +
            std::to_string(requestedGalMinor_.load()) + " response=" +
            std::to_string(majorCode) + "." + std::to_string(minorCode) +
            " status=" + std::to_string(static_cast<int>(status));
        nativeDiag(3, "gal", reason);
        triggerAbort(reason);
        return;
    }

    try {
        cryptor_->doHandshake();
        auto hsData = cryptor_->readHandshakeBuffer();
        if (!hsData.empty()) {
            auto promise = aasdk::channel::SendPromise::defer(*strand_);
            promise->then([]() {},
                [this](const auto& e) { this->onChannelError(e); });
            controlChannel_->sendHandshake(std::move(hsData), std::move(promise));
        }
    } catch (const std::exception& e) {
        LOGE("Handshake initiation failed: %s", e.what());
    }
    controlChannel_->receive(shared_from_this());
}

void JniSession::onHandshake(const aasdk::common::DataConstBuffer& payload)
{
    LOGI("Handshake data received (%zu bytes)", payload.size);

    try {
        cryptor_->writeHandshakeBuffer(payload);
        auto complete = cryptor_->doHandshake();

        if (complete) {
            LOGI("TLS handshake complete Ã¢â‚¬â€ sending AuthComplete");
            aap_protobuf::service::control::message::AuthResponse authResponse;
            authResponse.set_status(0);
            auto promise = aasdk::channel::SendPromise::defer(*strand_);
            promise->then([]() {},
                [this](const auto& e) { this->onChannelError(e); });
            controlChannel_->sendAuthComplete(authResponse, std::move(promise));
        } else {
            auto hsData = cryptor_->readHandshakeBuffer();
            if (!hsData.empty()) {
                auto promise = aasdk::channel::SendPromise::defer(*strand_);
                promise->then([]() {},
                    [this](const auto& e) { this->onChannelError(e); });
                controlChannel_->sendHandshake(std::move(hsData), std::move(promise));
            }
        }
    } catch (const std::exception& e) {
        LOGE("Handshake processing failed: %s", e.what());
    }
    controlChannel_->receive(shared_from_this());
}

void JniSession::onServiceDiscoveryRequest(
    const aap_protobuf::service::control::message::ServiceDiscoveryRequest& request)
{
    LOGI("Service discovery request -- building response");
    // Log phone SDR request -- device identity + potential unknown fields
    if (request.has_device_name()) LOGI("  device_name: %s", request.device_name().c_str());
    if (request.has_label_text()) LOGI("  label_text: %s", request.label_text().c_str());
    if (request.has_phone_info()) {
        const auto& pi = request.phone_info();
        if (pi.has_instance_id()) LOGI("  phone instance_id: %s", pi.instance_id().c_str());
        if (pi.has_connectivity_lifetime_id()) LOGI("  phone connectivity_id: %s", pi.connectivity_lifetime_id().c_str());
        logProtoRaw("PhoneInfo", pi);
    }
    logProtoRaw("SDR-Request", request);

    aap_protobuf::service::control::message::ServiceDiscoveryResponse response;
    buildServiceDiscoveryResponse(response);

    // Whitelist the exact serialized message about to be sent; never dump identity or bytes.
    aap_protobuf::service::control::message::ServiceDiscoveryResponse serialized;
    if(serialized.ParseFromString(response.SerializeAsString())) {
        for(const auto& offer:sdrConfig_.secondaryOffers)for(const auto& channel:serialized.channels()) {
            if(channel.id()!=offer.channelId || !channel.has_media_sink_service())continue;
            const auto& sink=channel.media_sink_service();
            const auto prefix="OPTIONAL_AA_V1 nativeSession="+std::to_string(nativeGeneration_.load())+" channel="+std::to_string(channel.id());
            std::ostringstream identity;
            identity<<prefix<<" stage=optional_sdr displayPresent="<<sink.has_display_id()<<" display="<<sink.display_id()
                <<" rolePresent="<<sink.has_display_type()<<" role="<<sink.display_type()<<" codec="<<sink.available_type();
            LOGI("%s",identity.str().c_str());nativeDiag(1,"secondary-video",identity.str());
            for(const auto& config:sink.video_configs()) {
                std::ostringstream values;
                values<<prefix<<" stage=optional_sdr_config codec="<<config.video_codec_type()<<" resolution="<<config.codec_resolution()
                    <<" fps="<<config.frame_rate()<<" dpi="<<config.density()<<" realDpi="<<config.real_density()
                    <<" pixelAspectPresent="<<config.has_pixel_aspect_ratio_e4()<<" pixelAspect="<<config.pixel_aspect_ratio_e4()
                    <<" widthMargin="<<config.width_margin()<<" heightMargin="<<config.height_margin();
                LOGI("%s",values.str().c_str());nativeDiag(1,"secondary-video",values.str());
                const auto& ui=config.ui_config();
                const auto edges=[&](const char* field,bool present,const auto& rect) {
                    std::ostringstream line;line<<prefix<<" stage=optional_sdr_insets uiPresent="<<config.has_ui_config()
                        <<" field="<<field<<" present="<<present<<" l="<<rect.left()<<" t="<<rect.top()<<" r="<<rect.right()<<" b="<<rect.bottom();
                    LOGI("%s",line.str().c_str());nativeDiag(1,"secondary-video",line.str());
                };
                edges("margins",ui.has_margins(),ui.margins());
                edges("content",ui.has_content_insets(),ui.content_insets());
                edges("stable",ui.has_stable_content_insets(),ui.stable_content_insets());
            }
        }
    }

    auto promise = aasdk::channel::SendPromise::defer(*strand_);
    promise->then(
        [this]() {
            LOGI("SDR sent Ã¢â‚¬â€ starting all service handlers");
            const auto receipt="OPTIONAL_AA_V1 nativeSession="+std::to_string(nativeGeneration_.load())+" stage=sdr_send_complete optionalCount="+std::to_string(sdrConfig_.secondaryOffers.size())+" result=sent peerAcceptance=unknown";
            LOGI("%s",receipt.c_str());nativeDiag(1,"secondary-video",receipt);
            startAllHandlers();
            streaming_ = true;
            callVoidCallback(cbMethods_.onSessionStarted);
        },
        [this](const auto& e) {
            const auto receipt="OPTIONAL_AA_V1 nativeSession="+std::to_string(nativeGeneration_.load())+" stage=sdr_send_failed code="+std::to_string(static_cast<int>(e.getCode()))+" peerReason=unknown";
            LOGW("%s",receipt.c_str());nativeDiag(2,"secondary-video",receipt);
            this->onChannelError(e);
        });

    controlChannel_->sendServiceDiscoveryResponse(response, std::move(promise));
    controlChannel_->receive(shared_from_this());
}

void JniSession::onAudioFocusRequest(
    const aap_protobuf::service::control::message::AudioFocusRequest& request)
{
    auto focus_type = request.audio_focus_type();
    logProtoRaw("AudioFocusReq", request);
    // Match bridge logic: map request type → response state
    aap_protobuf::service::control::message::AudioFocusStateType state;
    switch (focus_type) {
        case aap_protobuf::service::control::message::AUDIO_FOCUS_GAIN:
            state = aap_protobuf::service::control::message::AUDIO_FOCUS_STATE_GAIN;
            break;
        case aap_protobuf::service::control::message::AUDIO_FOCUS_GAIN_TRANSIENT:
        case aap_protobuf::service::control::message::AUDIO_FOCUS_GAIN_TRANSIENT_MAY_DUCK:
            state = aap_protobuf::service::control::message::AUDIO_FOCUS_STATE_GAIN_TRANSIENT;
            break;
        case aap_protobuf::service::control::message::AUDIO_FOCUS_RELEASE:
            state = aap_protobuf::service::control::message::AUDIO_FOCUS_STATE_LOSS;
            break;
        default:
            state = aap_protobuf::service::control::message::AUDIO_FOCUS_STATE_LOSS;
            break;
    }
    LOGI("Audio focus request: type=%d → state=%d", (int)focus_type, (int)state);

    aap_protobuf::service::control::message::AudioFocusNotification response;
    response.set_focus_state(state);
    auto promise = aasdk::channel::SendPromise::defer(*strand_);
    promise->then([]() {}, [this](const auto& e) { this->onChannelError(e); });
    controlChannel_->sendAudioFocusResponse(response, std::move(promise));
    controlChannel_->receive(shared_from_this());

    if (cbMethods_.onAudioFocusRequest) {
        bool attached;
        JNIEnv* env = getEnv(attached);
        if (env) {
            env->CallVoidMethod(callbackRef_, cbMethods_.onAudioFocusRequest,
                                static_cast<jint>(request.audio_focus_type()));
        }
        releaseEnv(attached);
    }
}

void JniSession::sendUnsolicitedAudioFocusGain()
{
    // GM mute synchronization is built in. A primed unmuted state suppresses
    // the redundant initial GAIN; a primed mute sends LOSS once control is ready.
    flushHeadUnitAudioFocusState(headUnitMuteExplicit_.load());
}

bool JniSession::setHeadUnitMuted(bool muted)
{
    if (stopped_ || !ioService_) {
        nativeDiag(2, "audio", "HU mute state rejected: reason=session-retired");
        return false;
    }
    headUnitMuted_.store(muted);
    headUnitMuteExplicit_.store(true);
    auto self = shared_from_this();
    ioService_->post([self]() {
        // Suppress a redundant first GAIN, but still send GAIN after a queued LOSS.
        self->flushHeadUnitAudioFocusState(true);
    });
    nativeDiag(1, "audio", "HU mute state queued: muted=" +
               std::string(muted ? "true" : "false"));
    return true;
}

bool JniSession::primeHeadUnitMuted(bool muted)
{
    if (stopped_) return false;
    headUnitMuted_.store(muted);
    headUnitMuteExplicit_.store(true);
    nativeDiag(1, "audio", "HU mute state primed without send: muted=" +
               std::string(muted ? "true" : "false"));
    return true;
}

bool JniSession::flushHeadUnitAudioFocusState(bool suppressInitialUnmuted)
{
    if (stopped_ || !streaming_ || !controlChannel_ || !strand_) {
        nativeDiag(1, "audio", "HU mute state primed: muted=" +
                   std::string(headUnitMuted_.load() ? "true" : "false"));
        return false;
    }
    const bool muted = headUnitMuted_.load();
    const int desiredMute = muted ? 1 : 0;
    if (lastQueuedHeadUnitMute_ == desiredMute) return true;
    if (suppressInitialUnmuted && !muted && lastQueuedHeadUnitMute_ < 0) {
        nativeDiag(1, "audio", "AA audio focus sync outcome=suppressed: "
                   "state=GAIN reason=built-in-initial-unmuted");
        return true;
    }
    auto focus = muted
        ? aap_protobuf::service::control::message::AUDIO_FOCUS_STATE_LOSS
        : aap_protobuf::service::control::message::AUDIO_FOCUS_STATE_GAIN;
    const bool queued = sendUnsolicitedAudioFocusState(static_cast<int>(focus));
    if (queued) lastQueuedHeadUnitMute_ = desiredMute;
    return queued;
}

bool JniSession::sendUnsolicitedAudioFocusState(int state)
{
    if (stopped_ || !controlChannel_ || !strand_) {
        nativeDiag(2, "audio", "AA audio focus sync outcome=rejected: state=" +
                   std::to_string(state) + " reason=session-not-ready");
        return false;
    }
    const int desiredMute =
        state == static_cast<int>(
            aap_protobuf::service::control::message::AUDIO_FOCUS_STATE_LOSS) ? 1 : 0;
    auto self = shared_from_this();
    aap_protobuf::service::control::message::AudioFocusNotification notification;
    notification.set_focus_state(
        static_cast<aap_protobuf::service::control::message::AudioFocusStateType>(state));
    notification.set_unsolicited(true);
    auto promise = aasdk::channel::SendPromise::defer(*strand_);
    promise->then(
        [self, state]() {
            self->nativeDiag(1, "audio", "AA audio focus sync outcome=sent: state=" +
                             std::to_string(state));
        },
        [self, state, desiredMute](const aasdk::error::Error& e) {
            if (self->lastQueuedHeadUnitMute_ == desiredMute) {
                self->lastQueuedHeadUnitMute_ = -1;
            }
            self->nativeDiag(3, "audio", "AA audio focus sync outcome=failed: state=" +
                             std::to_string(state) + " error=" + e.what());
        });
    controlChannel_->sendAudioFocusResponse(notification, std::move(promise));
    return true;
}

void JniSession::onNavigationFocusRequest(
    const aap_protobuf::service::control::message::NavFocusRequestNotification& /*request*/)
{
    LOGI("Navigation focus request Ã¢â‚¬â€ granting");
    aap_protobuf::service::control::message::NavFocusNotification response;
    response.set_focus_type(aap_protobuf::service::control::message::NAV_FOCUS_PROJECTED);
    auto promise = aasdk::channel::SendPromise::defer(*strand_);
    promise->then([]() {}, [this](const auto& e) { this->onChannelError(e); });
    controlChannel_->sendNavigationFocusResponse(response, std::move(promise));
    controlChannel_->receive(shared_from_this());
}

void JniSession::onByeByeRequest(
    const aap_protobuf::service::control::message::ByeByeRequest& request)
{
    const char* reasonStr = "byebye_unknown";
    switch (request.reason()) {
        case aap_protobuf::service::control::message::USER_SELECTION:
            reasonStr = "byebye_user_selection"; break;
        case aap_protobuf::service::control::message::DEVICE_SWITCH:
            reasonStr = "byebye_device_switch"; break;
        case aap_protobuf::service::control::message::NOT_SUPPORTED:
            reasonStr = "byebye_not_supported"; break;
        case aap_protobuf::service::control::message::NOT_CURRENTLY_SUPPORTED:
            reasonStr = "byebye_not_currently_supported"; break;
        case aap_protobuf::service::control::message::PROBE_SUPPORTED:
            reasonStr = "byebye_probe_supported"; break;
        default: break;
    }
    LOGI("ByeBye request reason=%d (%s) - disconnecting",
         static_cast<int>(request.reason()), reasonStr);
    setStopReason(reasonStr);
    aap_protobuf::service::control::message::ByeByeResponse response;
    auto promise = aasdk::channel::SendPromise::defer(*strand_);
    // See onVideoFocusRequest: stop() joins ioThread_, so detach it to avoid
    // joining the thread we're running on.
    auto self = shared_from_this();
    promise->then(
        [self]() { self->requestStop(); },
        [self](const auto&) { self->requestStop(); });
    controlChannel_->sendShutdownResponse(response, std::move(promise));
}
void JniSession::onByeByeResponse(
    const aap_protobuf::service::control::message::ByeByeResponse& /*response*/)
{
    LOGI("ByeBye response received");
    // This callback runs on ioThread_. stop() joins ioThread_, so dispatch the
    // teardown off-thread rather than self-joining and aborting with EDEADLK.
    auto self = shared_from_this();
    self->requestStop();
}

void JniSession::onBatteryStatusNotification(
    const aap_protobuf::service::control::message::BatteryStatusNotification& notification)
{
    int level = notification.battery_level();
    bool charging = notification.critical_battery();

    if (cbMethods_.onPhoneBattery) {
        bool attached;
        JNIEnv* env = getEnv(attached);
        if (env) {
            env->CallVoidMethod(callbackRef_, cbMethods_.onPhoneBattery,
                                static_cast<jint>(level), static_cast<jboolean>(charging));
        }
        releaseEnv(attached);
    }
    controlChannel_->receive(shared_from_this());
}

void JniSession::onVoiceSessionRequest(
    const aap_protobuf::service::control::message::VoiceSessionNotification& request)
{
    bool active = request.status() == aap_protobuf::service::control::message::VOICE_SESSION_START;

    if (cbMethods_.onVoiceSession) {
        bool attached;
        JNIEnv* env = getEnv(attached);
        if (env) {
            env->CallVoidMethod(callbackRef_, cbMethods_.onVoiceSession,
                                static_cast<jboolean>(active));
        }
        releaseEnv(attached);
    }
    controlChannel_->receive(shared_from_this());
}

void JniSession::onPingRequest(
    const aap_protobuf::service::control::message::PingRequest& request)
{
    aap_protobuf::service::control::message::PingResponse response;
    response.set_timestamp(request.timestamp());
    auto promise = aasdk::channel::SendPromise::defer(*strand_);
    promise->then([]() {}, [](const auto&) {});
    controlChannel_->sendPingResponse(response, std::move(promise));
    controlChannel_->receive(shared_from_this());
}

void JniSession::onPingResponse(
    const aap_protobuf::service::control::message::PingResponse& response)
{
    if (pingOutstanding_ && response.timestamp() == pingTimestampUs_) {
        pingOutstanding_ = false;
        bool attached;
        JNIEnv* env = getEnv(attached);
        if (env && callbackRef_ && cbMethods_.onProtocolPong) {
            env->CallVoidMethod(callbackRef_, cbMethods_.onProtocolPong);
            if (env->ExceptionCheck()) env->ExceptionClear();
        }
        releaseEnv(attached);
    }
    controlChannel_->receive(shared_from_this());
}

void JniSession::sendPing()
{
    if (stopped_ || aborted_ || !controlChannel_) return;
    pingOutstanding_ = true;
    pingSentAtMs_ = nowMs();
    aap_protobuf::service::control::message::PingRequest request;
    pingTimestampUs_ = std::chrono::duration_cast<std::chrono::microseconds>(
        std::chrono::steady_clock::now().time_since_epoch()).count();
    request.set_timestamp(pingTimestampUs_);
    auto promise = aasdk::channel::SendPromise::defer(*strand_);
    promise->then([]() {}, [this](const auto& e) { this->onChannelError(e); });
    controlChannel_->sendPingRequest(request, std::move(promise));
}

void JniSession::schedulePing()
{
    if (stopped_ || aborted_) return;
    auto timer = std::make_shared<boost::asio::deadline_timer>(
        *ioService_, boost::posix_time::milliseconds(1500));
    timer->async_wait([this, timer, self = shared_from_this()](const boost::system::error_code& ec) {
        if (ec || stopped_ || aborted_) return;
        // Watchdog: outstanding ping for >8s = phone is gone, abort.
        if (pingOutstanding_) {
            int64_t ageMs = nowMs() - pingSentAtMs_.load();
            if (ageMs > 8000) {
                const auto line="OPTIONAL_AA_V1 nativeSession="+std::to_string(nativeGeneration_.load())+" stage=local_timeout boundary=pong ageMs="+std::to_string(ageMs)+" peerReason=unknown";
                LOGW("%s",line.c_str());nativeDiag(2,"secondary-video",line);
                triggerAbort("ping timeout (" + std::to_string(ageMs) + "ms)");
                return;
            }
        } else {
            sendPing();
        }
        schedulePing();
    });
}

int64_t JniSession::nowMs()
{
    return std::chrono::duration_cast<std::chrono::milliseconds>(
        std::chrono::steady_clock::now().time_since_epoch()).count();
}

void JniSession::triggerAbort(const std::string& reason)
{
    if (aborted_.exchange(true)) return;
    LOGW("Session abort: %s", reason.c_str());
    streaming_ = false;
    setStopReason(reason);
    // Only the elected off-IO closer may touch transport teardown. Notify Java
    // after close/join, not from the IO thread that the closer must join.
    requestStop();
}

void JniSession::onChannelError(const aasdk::error::Error& e)
{
    reportChannelError("control", e);
    // Before negotiation there is only one receive chain. A dead JNI reader
    // rejects it once, so the five-channel live-session escalation cannot fire.
    // Retire this exact owner now rather than retaining a dead pipe until the
    // startup watchdog and suppressing the phone's intervening redial requests.
    // Intentional stop/ByeBye keeps its existing reason and retirement owner.
    if (e.getCode() == aasdk::error::ErrorCode::OPERATION_ABORTED &&
        !streaming_ && !stopped_ && !byeByeSent_) {
        triggerAbort("startup transport closed before negotiation");
    }
}

void JniSession::reportChannelError(const char* channelName, const aasdk::error::Error& e)
{
    int64_t now = nowMs();
    bool shouldLog = true;
    bool escalate = false;
    int totalInWindow = 0;

    {
        std::lock_guard<std::mutex> lk(errorMu_);
        // Coalesce: at most one log per channel per second (with count summary)
        auto it = lastLogPerChannel_.find(channelName);
        if (it != lastLogPerChannel_.end() && (now - it->second) < 1000) {
            shouldLog = false;
        } else {
            lastLogPerChannel_[channelName] = now;
        }
        // Escalation: count errors across all channels in a 2s window
        if (firstErrorAtMs_ == 0 || (now - firstErrorAtMs_) > 2000) {
            firstErrorAtMs_ = now;
            errorCount_ = 1;
        } else {
            errorCount_++;
        }
        totalInWindow = errorCount_;
        // 5+ channel errors within 2s = remote disconnect, abort.
        if (errorCount_ >= 5) escalate = true;
    }

    if (shouldLog) {
        LOGE("%s channel error: %s (%d errors in 2s window)",
             channelName, e.what(), totalInWindow);
    }

    if (cbMethods_.onError && callbackRef_ && shouldLog) {
        bool attached;
        JNIEnv* env = getEnv(attached);
        if (env) {
            jstring msg = env->NewStringUTF(e.what());
            env->CallVoidMethod(callbackRef_, cbMethods_.onError, msg);
            env->DeleteLocalRef(msg);
        }
        releaseEnv(attached);
    }

    if (escalate && !aborted_) {
        triggerAbort("channel-error escalation (" + std::to_string(totalInWindow) +
                     " errors in 2s, last on " + std::string(channelName) + ")");
    }
}

// ============================================================================
// IVideoMediaSinkServiceEventHandler Ã¢â‚¬â€ video from phone
// ============================================================================

void JniSession::onChannelOpenRequest(
    const aap_protobuf::service::control::message::ChannelOpenRequest& request)
{
    LOGI("Video channel open request");
    logProtoRaw("VideoChannelOpen", request);
    aap_protobuf::service::control::message::ChannelOpenResponse response;
    response.set_status(aap_protobuf::shared::STATUS_SUCCESS);
    auto promise = aasdk::channel::SendPromise::defer(*strand_);
    promise->then([]() {}, [this](const auto& e) { this->onChannelError(e); });
    videoChannel_->sendChannelOpenResponse(response, std::move(promise));
    videoChannel_->receive(shared_from_this());
}

void JniSession::onMediaChannelSetupRequest(
    const aap_protobuf::service::media::shared::message::Setup& request)
{
    LOGI("Video setup from phone: type=%d (0=H264 1=H265 2=VP9)", request.type());
    logProtoRaw("VideoSetup", request);
    negotiatedCodecType_ = request.type();

    // Notify Kotlin of the negotiated codec type so the decoder configures correctly
    if (cbMethods_.onVideoCodecConfigured && callbackRef_) {
        bool attached;
        JNIEnv* env = getEnv(attached);
        if (env) {
            env->CallVoidMethod(callbackRef_, cbMethods_.onVideoCodecConfigured,
                                static_cast<jint>(request.type()));
        }
        releaseEnv(attached);
    }

    aap_protobuf::service::media::shared::message::Config config;
    config.set_status(aap_protobuf::service::media::shared::message::Config::STATUS_READY);
    config.set_max_unacked(mediaSetupMaxUnacked());
    if (sdrConfig_.autoNegotiate) {
        // Auto mode: accept every config we advertised.
        int n = advertisedVideoConfigCount_.load();
        if (n <= 0) n = 1;
        for (int i = 0; i < n; i++) {
            config.add_configuration_indices(i);
        }
    } else {
        // Manual mode: only accept the single configured resolution
        config.add_configuration_indices(0);
    }
    auto promise = aasdk::channel::SendPromise::defer(*strand_);
    promise->then([]() {}, [this](const auto& e) { this->onChannelError(e); });
    videoChannel_->sendChannelSetupResponse(config, std::move(promise));

    // Send VIDEO_FOCUS_PROJECTED immediately after setup — the phone's
    // ProjectionWindowManager waits for this before it can start projection.
    // unsolicited=true: we're declaring our state proactively (not in reply).
    currentVideoFocus_.store(
        aap_protobuf::service::media::video::message::VIDEO_FOCUS_PROJECTED);
    LOGI("Sending VIDEO_FOCUS_PROJECTED after setup (unsolicited)");
    nativeDiag(1, "vfocus", "us->phone VideoFocusIndication PROJECTED unsolicited=true (post-setup)");
    aap_protobuf::service::media::video::message::VideoFocusNotification focus;
    focus.set_focus(aap_protobuf::service::media::video::message::VIDEO_FOCUS_PROJECTED);
    focus.set_unsolicited(true);
    auto focusPromise = aasdk::channel::SendPromise::defer(*strand_);
    focusPromise->then([]() {}, [this](const auto& e) { this->onChannelError(e); });
    videoChannel_->sendVideoFocusIndication(focus, std::move(focusPromise));

    videoChannel_->receive(shared_from_this());
}

void JniSession::onMediaChannelStartIndication(
    const aap_protobuf::service::media::shared::message::Start& indication)
{
    if (stopped_.load()) return;
    const int index = indication.configuration_index();
    const int64_t selectionEpoch = selectedVideoEpoch_.fetch_add(1) + 1;
    std::pair<int, int> selected{0, 0};
    if (index >= 0 && static_cast<size_t>(index) < advertisedVideoGeometry_.size()) {
        selected = advertisedVideoGeometry_[index];
    }
    // Publish synchronously before focus acknowledgment can start frame flow.
    bool attached = false;
    bool published = false;
    if (auto* env = getEnv(attached)) {
        if (callbackRef_ && cbMethods_.onVideoGeometrySelected) {
            env->CallVoidMethod(callbackRef_, cbMethods_.onVideoGeometrySelected,
                                static_cast<jint>(selected.first),
                                static_cast<jint>(selected.second),
                                static_cast<jlong>(selectionEpoch));
            published = !env->ExceptionCheck();
            if (!published) env->ExceptionClear();
        }
        releaseEnv(attached);
    }
    if (!published) {
        selectedVideoEpoch_.fetch_add(1); // Revoke even a partially published callback.
        LOGW("Selected video geometry publication failed; withholding focus acknowledgment");
        return;
    }
    nativeDiag(1, "input", "Selected video geometry: index=" + std::to_string(index) +
               " size=" + std::to_string(selected.first) + "x" + std::to_string(selected.second));
    activeVideoSessionId_.store(indication.session_id());
    LOGI("Video stream starting: session=%d config_idx=%d",
         indication.session_id(), indication.configuration_index());
    logProtoRaw("VideoStart", indication);
    reportGalStartEnvelope("video", indication);
    nativeDiag(1, "video", "phone->us VideoStart session=" +
               std::to_string(indication.session_id()) + " config_idx=" +
               std::to_string(indication.configuration_index()) +
               " -> replying VideoFocusIndication PROJECTED");

    currentVideoFocus_.store(
        aap_protobuf::service::media::video::message::VIDEO_FOCUS_PROJECTED);
    aap_protobuf::service::media::video::message::VideoFocusNotification focus;
    focus.set_focus(aap_protobuf::service::media::video::message::VIDEO_FOCUS_PROJECTED);
    focus.set_unsolicited(false);
    auto promise = aasdk::channel::SendPromise::defer(*strand_);
    promise->then([]() {}, [this](const auto& e) { this->onChannelError(e); });
    videoChannel_->sendVideoFocusIndication(focus, std::move(promise));

    videoChannel_->receive(shared_from_this());
}

void JniSession::onMediaChannelStopIndication(
    const aap_protobuf::service::media::shared::message::Stop& /*indication*/)
{
    activeVideoSessionId_.store(0);
    LOGI("Video stream stopping");
    nativeDiag(2, "video", "phone->us VideoStop (stream stopping)");
    videoChannel_->receive(shared_from_this());
}

void JniSession::onMediaWithTimestampIndication(
    aasdk::messenger::Timestamp::ValueType timestamp,
    const aasdk::common::DataConstBuffer& buffer)
{
    // Hot path Ã¢â‚¬â€ video frame. Send ACK immediately (flow control).
    aap_protobuf::service::media::source::message::Ack ack;
    ack.set_session_id(videoAckSessionId(activeVideoSessionId_.load()));
    ack.set_ack(1);
    auto promise = aasdk::channel::SendPromise::defer(*strand_);
    promise->then([]() {}, [](const auto&) {});
    videoChannel_->sendMediaAckIndication(ack, std::move(promise));

    // Detect IDR (keyframe) and codec config from NAL headers.
    // Use the negotiated codec type to avoid false positives — H.265 NAL bytes
    // can accidentally match H.264 types (e.g., H.265 IDR_N_LP 0x28 matches H.264 PPS 8).
    bool isKeyFrame = false;
    bool isCodecConfig = false;
    int codec = negotiatedCodecType_.load();
    // Scan ALL NAL units in the buffer, not just the first one.
    // H.265 phones often send VPS+SPS+PPS+IDR combined in a single buffer.
    // Only checking the first NAL (VPS) would miss the embedded IDR, causing
    // the Kotlin side to never queue the keyframe → green video for 30-45s
    // until the phone's natural GOP interval sends a standalone IDR.
    if (buffer.size >= 5) {
        const uint8_t* d = buffer.cdata;
        size_t pos = 0;
        while (pos < buffer.size - 3) {
            // Find next start code (0x000001 or 0x00000001)
            size_t nalStart = 0;
            bool found = false;
            if (d[pos] == 0 && d[pos+1] == 0) {
                if (pos + 3 < buffer.size && d[pos+2] == 0 && d[pos+3] == 1) {
                    nalStart = pos + 4;
                    found = true;
                } else if (d[pos+2] == 1) {
                    nalStart = pos + 3;
                    found = true;
                }
            }
            if (!found) { pos++; continue; }
            if (nalStart >= buffer.size) break;

            if (codec == 7) {
                uint8_t hevcNalType = (d[nalStart] >> 1) & 0x3F;
                if (hevcNalType >= 16 && hevcNalType <= 21) isKeyFrame = true;
                if (hevcNalType == 32 || hevcNalType == 33 || hevcNalType == 34) isCodecConfig = true;
            } else {
                uint8_t nalType = d[nalStart] & 0x1F;
                if (nalType == 5) isKeyFrame = true;
                if (nalType == 7 || nalType == 8) isCodecConfig = true;
            }
            // Early exit if both flags found
            if (isKeyFrame && isCodecConfig) break;
            pos = nalStart + 1;
        }
    }

    // Build flags matching VideoFrame.FLAG_* constants
    jint flags = 0;
    if (isKeyFrame) flags |= 0x0001;     // FLAG_KEYFRAME
    if (isCodecConfig) flags |= 0x0002;  // FLAG_CODEC_CONFIG

    // Log combined config+keyframe detection (H.265 VPS+SPS+PPS+IDR in one buffer)
    if (isKeyFrame && isCodecConfig) {
        LOGI("Video frame: combined config+keyframe detected (%zu bytes, codec=%d)",
             buffer.size, codec);
    }

    // Dispatch to Kotlin
    if (cbMethods_.onVideoFrame && callbackRef_) {
        bool attached;
        JNIEnv* env = getEnv(attached);
        if (env) {
            jbyteArray jdata = env->NewByteArray(static_cast<jsize>(buffer.size));
            env->SetByteArrayRegion(jdata, 0, static_cast<jsize>(buffer.size),
                                    reinterpret_cast<const jbyte*>(buffer.cdata));
            env->CallVoidMethod(callbackRef_, cbMethods_.onVideoFrame,
                                jdata, static_cast<jlong>(timestamp),
                                static_cast<jint>(sdrConfig_.videoWidth),
                                static_cast<jint>(sdrConfig_.videoHeight),
                                flags);
            env->DeleteLocalRef(jdata);
        }
        releaseEnv(attached);
    }

    videoChannel_->receive(shared_from_this());
}

void JniSession::onMediaIndication(const aasdk::common::DataConstBuffer& buffer)
{
    onMediaWithTimestampIndication(0, buffer);
}

void JniSession::onMediaOptions(const aasdk::common::DataConstBuffer& buffer)
{
    reportMediaOptions("video", buffer);
}

void JniSession::onVideoFocusRequest(
    const aap_protobuf::service::media::video::message::VideoFocusRequestNotification& request)
{
    int mode = request.has_mode() ? static_cast<int>(request.mode()) : -1;
    int reason = request.has_reason() ? static_cast<int>(request.reason()) : -1;
    LOGI("Video focus request from phone: mode=%d reason=%d "
         "(focus 1=PROJECTED 2=NATIVE 3=NATIVE_TRANSIENT; "
         "reason 1=PHONE_SCREEN_OFF 2=LAUNCH_NATIVE)", mode, reason);
    nativeDiag(2, "vfocus", "phone->us VideoFocusRequest mode=" + std::to_string(mode) +
               " reason=" + std::to_string(reason) +
               " (mode 1=PROJECTED 2=NATIVE 3=NATIVE_TRANSIENT; reason 1=PHONE_SCREEN_OFF 2=LAUNCH_NATIVE)");

    // VIDEO_FOCUS_NATIVE = user tapped "Exit" in the AA app launcher on the
    // phone (the phone never sends ByeBye for this; it just asks us to show
    // our native UI). Mirror headunit-revived's AapControl.kt behavior: ack
    // with NATIVE focus, mark this as a user exit, and tear down the session.
    // The Kotlin onSessionStopped("byebye_user_selection") handler then drives
    // MainActivity to finishAndRemoveTask() (returns AAOS to its launcher).
    if (mode == static_cast<int>(aap_protobuf::service::media::video::message::VIDEO_FOCUS_NATIVE)) {
        LOGI("VIDEO_FOCUS_NATIVE received - treating as user Exit, stopping session");
        currentVideoFocus_.store(
            aap_protobuf::service::media::video::message::VIDEO_FOCUS_NATIVE);
        aap_protobuf::service::media::video::message::VideoFocusNotification focus;
        focus.set_focus(aap_protobuf::service::media::video::message::VIDEO_FOCUS_NATIVE);
        focus.set_unsolicited(false);
        auto promise = aasdk::channel::SendPromise::defer(*strand_);
        // stop() joins ioThread_; if we called it directly from this promise
        // callback we'd be joining the thread we're running on (UB / silent
        // abort — observed: the Kotlin onSessionStopped JNI call never fires,
        // so cluster teardown is skipped). Detach onto a worker so stop() can
        // safely join the io_thread.
        auto self = shared_from_this();
        promise->then(
            [self]() {
                self->setStopReason("byebye_user_selection");
                self->requestStop();
            },
            [self](const auto&) {
                self->setStopReason("byebye_user_selection");
                self->requestStop();
            });
        videoChannel_->sendVideoFocusIndication(focus, std::move(promise));
        return;
    }

    // PROJECTED / NATIVE_TRANSIENT (e.g. day/night theme transitions, phone
    // screen off) — keep projecting. Reply with our current focus state.
    int reply = currentVideoFocus_.load();
    LOGI("Replying with current focus=%d", reply);
    nativeDiag(1, "vfocus", "us->phone VideoFocusIndication (reply) focus=" +
               std::to_string(reply) + " unsolicited=false");
    aap_protobuf::service::media::video::message::VideoFocusNotification focus;
    focus.set_focus(
        static_cast<aap_protobuf::service::media::video::message::VideoFocusMode>(reply));
    focus.set_unsolicited(false);
    auto promise = aasdk::channel::SendPromise::defer(*strand_);
    promise->then([]() {}, [this](const auto& e) { this->onChannelError(e); });
    videoChannel_->sendVideoFocusIndication(focus, std::move(promise));

    videoChannel_->receive(shared_from_this());
}

// ============================================================================
// startAllHandlers() Ã¢â‚¬â€ begin receiving on all service channels
// ============================================================================

void JniSession::retireSecondaryVideo(int channelId, int64_t expectedGeneration, std::function<bool()> currentRegistry)
{
    if(expectedGeneration<=0 || nativeGeneration_.load()!=expectedGeneration || stopped_.load())return;
    // A stopped executor may retain this task indefinitely; it must not own the session.
    strand_->post([weakSelf=weak_from_this(),channelId,expectedGeneration,currentRegistry=std::move(currentRegistry)]{
        const auto self=weakSelf.lock();
        if(!self || self->stopped_.load() || self->nativeGeneration_.load()!=expectedGeneration || !currentRegistry())return;
        const auto found=self->optionalVideos_.find(channelId);
        if(found!=self->optionalVideos_.end() && found->second.handler)found->second.handler->retire();
    });
}

void JniSession::startAllHandlers()
{
    LOGI("Starting all service handlers");

    // Video channel — must start receiving before phone sends channel open request
    videoChannel_->receive(shared_from_this());

    for (auto& [channelId, output] : optionalVideos_) {
      const auto offer = std::find_if(sdrConfig_.secondaryOffers.begin(), sdrConfig_.secondaryOffers.end(),
          [channelId](const ClusterVideoOffer& value) { return value.channelId == channelId; });
      if (offer == sdrConfig_.secondaryOffers.end()) continue;
      if(output.input)output.input->start();
      try {
        output.handler = std::make_shared<ClusterVideoHandler>(
            *strand_, output.channel, sdrConfig_.useActiveMediaSessionIds, 2,
            [this,channelId](uint64_t epoch, int codec, int index, int session, bool active) {
                bool attached = false;
                auto* env = getEnv(attached);
                bool ok = false;
                if (env && callbackRef_ && !stopped_.load()) {
                    if(cbMethods_.onSecondaryVideoState)
                        env->CallVoidMethod(callbackRef_, cbMethods_.onSecondaryVideoState, static_cast<jint>(channelId),
                            static_cast<jlong>(epoch), static_cast<jint>(codec),
                            static_cast<jint>(index), static_cast<jint>(session), static_cast<jboolean>(active));
                    else if(channelId==3 && cbMethods_.onClusterVideoState)
                        env->CallVoidMethod(callbackRef_, cbMethods_.onClusterVideoState,
                            static_cast<jlong>(epoch), static_cast<jint>(codec),
                            static_cast<jint>(index), static_cast<jint>(session), static_cast<jboolean>(active));
                    ok = !env->ExceptionCheck();
                    if (!ok) env->ExceptionClear(); // optional callback cannot poison main/audio JNI
                }
                releaseEnv(attached);
                return ok;
            },
            [this,channelId](const uint8_t* bytes, size_t size, uint64_t timestamp, uint64_t epoch, int flags) {
                bool attached = false;
                auto* env = getEnv(attached);
                bool ok = false;
                if (env && callbackRef_ && !stopped_.load()) {
                    jbyteArray data = env->NewByteArray(static_cast<jsize>(size));
                    if (data) {
                        env->SetByteArrayRegion(data, 0, static_cast<jsize>(size), reinterpret_cast<const jbyte*>(bytes));
                        if (!env->ExceptionCheck() && !stopped_.load()) {
                            if(cbMethods_.onSecondaryVideoFrame)
                                env->CallVoidMethod(callbackRef_, cbMethods_.onSecondaryVideoFrame, static_cast<jint>(channelId),data,
                                    static_cast<jlong>(timestamp), static_cast<jlong>(epoch), static_cast<jint>(flags));
                            else if(channelId==3 && cbMethods_.onClusterVideoFrame)
                                env->CallVoidMethod(callbackRef_, cbMethods_.onClusterVideoFrame,data,
                                    static_cast<jlong>(timestamp), static_cast<jlong>(epoch), static_cast<jint>(flags));
                            ok = !env->ExceptionCheck();
                        }
                        env->DeleteLocalRef(data);
                    }
                    if (env->ExceptionCheck()) env->ExceptionClear();
                }
                releaseEnv(attached);
                return ok;
            }, [this](const std::string& fields) {
                const auto line="OPTIONAL_AA_V1 nativeSession="+std::to_string(nativeGeneration_.load())+" "+fields;
                LOGI("%s",line.c_str());nativeDiag(1,"secondary-video",line);
            }, offer->codecType);
        output.handler->start();
      } catch(const std::exception& e) {
        nativeDiag(2,"secondary-video","OPTIONAL_AA_V1 stage=handler_start_failed reason=native_exception");
        if(output.handler)output.handler->retire();
      }
    }

    // Audio handlers (3 instances Ã¢â‚¬â€ same class, different channel types)
    mediaAudioHandler_ = std::make_shared<JniAudioSinkHandler>(
        *strand_, mediaAudioChannel_, *this, JniAudioSinkHandler::AudioType::Media);
    mediaAudioHandler_->start();

    guidanceAudioHandler_ = std::make_shared<JniAudioSinkHandler>(
        *strand_, guidanceAudioChannel_, *this, JniAudioSinkHandler::AudioType::Guidance);
    guidanceAudioHandler_->start();

    systemAudioHandler_ = std::make_shared<JniAudioSinkHandler>(
        *strand_, systemAudioChannel_, *this, JniAudioSinkHandler::AudioType::System);
    systemAudioHandler_->start();

    // Sensor handler
    sensorHandler_ = std::make_shared<JniSensorHandler>(*strand_, sensorChannel_, *this);
    sensorHandler_->start();

    // Input handler
    inputHandler_ = std::make_shared<JniInputHandler>(*strand_, inputChannel_, *this);
    inputHandler_->start();

    // Mic handler
    micHandler_ = std::make_shared<JniMicHandler>(*strand_, micChannel_, *this);
    micHandler_->start();

    // Navigation status handler
    navHandler_ = std::make_shared<JniNavStatusHandler>(*strand_, navChannel_, *this);
    navHandler_->start();

    // Media playback status handler
    if (mediaStatusChannel_) {
        mediaStatusHandler_ = std::make_shared<JniMediaStatusHandler>(
            *strand_, mediaStatusChannel_, *this);
        mediaStatusHandler_->start();
    }

    // Phone status handler
    if (phoneStatusChannel_) {
        phoneStatusHandler_ = std::make_shared<JniPhoneStatusHandler>(
            *strand_, phoneStatusChannel_, *this);
        phoneStatusHandler_->start();
    }

    // Bluetooth handler
    if (bluetoothChannel_) {
        bluetoothHandler_ = std::make_shared<JniBluetoothHandler>(
            *strand_, bluetoothChannel_, *this);
        bluetoothHandler_->start();
    }

    LOGI("OPTIONAL_AA_V1 nativeSession=%lld stage=handlers_started optionalCount=%zu; exact channel tokens logged by each optional handler", static_cast<long long>(nativeGeneration_.load()), optionalVideos_.size());

    // Send initial ping (bridge does this — phone expects HU to initiate pings)
    sendPing();
    schedulePing();

    // Don't send VideoFocusIndication here — wait for phone to open the video channel first.
    // The phone's projection state machine expects to control video focus timing.
}

// ============================================================================
// buildServiceDiscoveryResponse() Ã¢â‚¬â€ tell phone what we support
// ============================================================================

void JniSession::buildServiceDiscoveryResponse(
    aap_protobuf::service::control::message::ServiceDiscoveryResponse& response)
{
    response.mutable_channels()->Reserve(256);

    // v1.6 protocol fields (matches bridge-mode live_session.cpp)
    response.set_driver_position(
        sdrConfig_.driverPosition == 1
            ? aap_protobuf::service::control::message::DRIVER_POSITION_RIGHT
            : aap_protobuf::service::control::message::DRIVER_POSITION_LEFT);
    response.set_display_name("OpenAutoLink");
    response.set_probe_for_support(false);
    response.set_can_play_native_media_during_vr(false);

    // Connection config with ping
    auto* connCfg = response.mutable_connection_configuration();
    auto* ping = connCfg->mutable_ping_configuration();
    ping->set_timeout_ms(5000);
    ping->set_interval_ms(1500);
    ping->set_high_latency_threshold_ms(500);
    ping->set_tracked_ping_count(5);

    // HeadUnitInfo (v1.6)
    auto* hui = response.mutable_headunit_info();
    hui->set_make(sdrConfig_.vehicleMake);
    hui->set_model(sdrConfig_.vehicleModel);
    hui->set_year(sdrConfig_.vehicleYear);
    hui->set_vehicle_id("OAL-JNI-1");
    hui->set_head_unit_make("OpenAutoLink");
    hui->set_head_unit_model("Direct JNI");
    hui->set_head_unit_software_build("1");
    hui->set_head_unit_software_version("1.0");

    // Deprecated fields for backward compat (bridge sets these too)
    response.set_head_unit_make("OpenAutoLink");
    response.set_model(sdrConfig_.vehicleModel);
    response.set_year(sdrConfig_.vehicleYear);
    response.set_vehicle_id("OAL-JNI-1");
    response.set_head_unit_model("Direct JNI");
    response.set_head_unit_software_build("1");
    response.set_head_unit_software_version("1.0");

    // Session configuration (bitmask: bit0=hide clock, bit1=hide signal, bit2=hide battery)
    {
        int session_config = 0;
        if (sdrConfig_.hideClock)   session_config |= 1;
        if (sdrConfig_.hideSignal)  session_config |= 2;
        if (sdrConfig_.hideBattery) session_config |= 4;
        response.set_session_configuration(session_config);
    }

    // InputSourceService exposes one touchscreen coordinate space for the
    // display. In auto mode Gearhead consistently selects the first accepted
    // video config, so advertise that same tier for touch. Keeping the saved
    // manual size here while auto selected 4K caused the measured 0.1.461
    // video=3840x2160 / touch=2560x1440 mismatch.
    advertisedVideoGeometry_.clear();
    int touchWidth = sdrConfig_.videoWidth;
    int touchHeight = sdrConfig_.videoHeight;

    // ---- Video channel (matches bridge exactly — NO audio_type) ----
    { auto* svc = response.add_channels();
      svc->set_id(2); // VIDEO — Java uses 2 (MEDIA_SINK), works with localhost proxy
      auto* ms = svc->mutable_media_sink_service();
      const bool useH265 = (sdrConfig_.videoCodec == "h265" ||
                            sdrConfig_.videoCodec == "hevc");
      const auto selectedVideoCodec = useH265
          ? aap_protobuf::service::media::shared::message::MEDIA_CODEC_VIDEO_H265
          : aap_protobuf::service::media::shared::message::MEDIA_CODEC_VIDEO_H264_BP;
      const bool singleVideoCodecFamily = sdrConfig_.singleVideoCodecFamily;
      const auto topLevelVideoCodec = gal::selectTopLevelVideoCodec(
          singleVideoCodecFamily,
          selectedVideoCodec,
          aap_protobuf::service::media::shared::message::MEDIA_CODEC_VIDEO_H264_BP);
      ms->set_available_type(topLevelVideoCodec);
      ms->set_available_while_in_call(true);

      using VRes = aap_protobuf::service::media::sink::message::VideoCodecResolutionType;
      using VFps = aap_protobuf::service::media::sink::message::VideoFrameRateType;
      auto fps = sdrConfig_.videoFps >= 60 ? VFps::VIDEO_FPS_60 : VFps::VIDEO_FPS_30;

      // Codec frame size for each VRes enum value. Index 0 unused. 1-5 land-
      // scape tiers, 6-9 portrait variants of 720p/1080p/1440p/4K.
      struct CodecDims { int w, h; };
      static constexpr CodecDims kDims[] = {
          {0, 0},                 // 0 unused
          {800, 480},             // 1 VIDEO_800x480
          {1280, 720},            // 2 VIDEO_1280x720
          {1920, 1080},           // 3 VIDEO_1920x1080
          {2560, 1440},           // 4 VIDEO_2560x1440
          {3840, 2160},           // 5 VIDEO_3840x2160
          {720, 1280},            // 6 VIDEO_720x1280
          {1080, 1920},           // 7 VIDEO_1080x1920
          {1440, 2560},           // 8 VIDEO_1440x2560
          {2160, 3840},           // 9 VIDEO_2160x3840
      };

      // Auto-margin: pick wm/hm so the inner content rect of the codec
      // frame has the same aspect ratio as the panel. Renderer then zooms
      // and clips the margin pixels off-screen → uniform square-pixel scale.
      // Returns (wm, hm). Both 0 when codec aspect already matches panel.
      auto autoMargins = [&](int codecW, int codecH) -> std::pair<int,int> {
          if (sdrConfig_.panelWidth <= 0 || sdrConfig_.panelHeight <= 0) {
              return {0, 0};
          }
          double codecAR = static_cast<double>(codecW) / codecH;
          double panelAR = static_cast<double>(sdrConfig_.panelWidth) /
                           sdrConfig_.panelHeight;
          if (std::abs(codecAR - panelAR) / panelAR < 0.005) return {0, 0};
          if (codecAR > panelAR) {
              // Codec wider than panel → trim left/right
              int innerW = static_cast<int>(std::lround(codecH * panelAR));
              int wm = std::max(0, codecW - innerW);
              return {wm, 0};
          } else {
              // Codec taller than panel → trim top/bottom
              int innerH = static_cast<int>(std::lround(codecW / panelAR));
              int hm = std::max(0, codecH - innerH);
              return {0, hm};
          }
      };

      bool hasSafeArea = sdrConfig_.safeAreaTop > 0 || sdrConfig_.safeAreaBottom > 0 ||
                         sdrConfig_.safeAreaLeft > 0 || sdrConfig_.safeAreaRight > 0;
      auto applySafeArea = [&](auto* vc) {
          if (hasSafeArea) {
              auto* insets = vc->mutable_ui_config()->mutable_content_insets();
              if (sdrConfig_.safeAreaTop > 0) insets->set_top(sdrConfig_.safeAreaTop);
              if (sdrConfig_.safeAreaBottom > 0) insets->set_bottom(sdrConfig_.safeAreaBottom);
              if (sdrConfig_.safeAreaLeft > 0) insets->set_left(sdrConfig_.safeAreaLeft);
              if (sdrConfig_.safeAreaRight > 0) insets->set_right(sdrConfig_.safeAreaRight);
          }
      };

      auto applyVideoConfig = [&](auto* vc, int tier) {
          // Margins:
          //  - autoMargins=true (default): compute from panel AR per tier.
          //  - autoMargins=false: send literal user-set marginWidth/Height
          //    (0 = no margins, decoder stretches full codec frame).
          int wm = 0;
          int hm = 0;
          if (sdrConfig_.autoMargins) {
              auto pr = autoMargins(kDims[tier].w, kDims[tier].h);
              wm = pr.first;
              hm = pr.second;
          } else {
              wm = sdrConfig_.marginWidth;
              hm = sdrConfig_.marginHeight;
          }
          if (wm > 0) vc->set_width_margin(wm);
          if (hm > 0) vc->set_height_margin(hm);
          // Mirror GM: split total margins between all four field-1 edges.
          // When hidden UI exists, the helper emits explicit zero edges too.
          gal::applyVideoMarginsAndHiddenUi(
              vc, wm, hm,
              sdrConfig_.modernDisplayPolicy,
              sdrConfig_.hideClock, sdrConfig_.hideBattery, sdrConfig_.hideSignal);
          if (sdrConfig_.pixelAspectE4 > 0) vc->set_pixel_aspect_ratio_e4(sdrConfig_.pixelAspectE4);
          if (sdrConfig_.realDensity > 0) vc->set_real_density(sdrConfig_.realDensity);
          if (sdrConfig_.viewingDistanceMm > 0) vc->set_viewing_distance(sdrConfig_.viewingDistanceMm);
          if (sdrConfig_.decoderAdditionalDepth > 0) vc->set_decoder_additional_depth(sdrConfig_.decoderAdditionalDepth);
          applySafeArea(vc);
      };

      auto computeDensity = [&](int tier) -> int {
          if (sdrConfig_.targetLayoutWidthDp > 0) {
              // Density is based on the drawable AA content width, not the
              // outer codec frame. This keeps physical UI size stable across
              // display modes, panel aspect ratios, margins, and whichever
              // resolution index Gearhead selects in auto negotiation.
              int densityWidth = kDims[tier].w;
              int wm = 0;
              if (sdrConfig_.autoMargins) {
                  wm = autoMargins(kDims[tier].w, kDims[tier].h).first;
              } else {
                  wm = sdrConfig_.marginWidth;
              }
              densityWidth = std::max(1, densityWidth - wm);
              int dpi = (densityWidth * 160) / sdrConfig_.targetLayoutWidthDp;
              dpi = std::max(dpi, 80);
              LOGI("Auto density: tier=%d innerW=%d targetDp=%d dpi=%d",
                   tier, densityWidth, sdrConfig_.targetLayoutWidthDp, dpi);
              return dpi;
          }
          return sdrConfig_.videoDpi;
      };

      if (sdrConfig_.autoNegotiate) {
          // Auto mode: advertise multiple resolution tiers for the user's
          // chosen codec only. We do NOT mix codec families in one modern GAL
          // display; Gearhead selects the first supported tier in that family.
          //
          // Codec preference (videoCodec):
          //   "h264" → up to 1080p
          //   "h265" → prefer 1440p with lower compatibility tiers (4K manual only)
          //   else → fall back to h264
          //
          // Mirrors GM's GALDisplayManager.getVideoConfigList() which only
          // ever advertises H.264 BP at [1920x1080, 1280x720, 800x480].
          bool portrait = (sdrConfig_.panelWidth > 0 &&
                           sdrConfig_.panelHeight > 0 &&
                           sdrConfig_.panelWidth < sdrConfig_.panelHeight);
          // Tier order: largest-to-smallest. Phone iterates and picks the
          // first it accepts. H.264 BP is reliable up to 1080p; H.265 is
          // needed for 1440p / 4K.
          int tiers[5];
          int tierCount;

          if (useH265) {
              if (portrait) {
                  tiers[0] = 8; tiers[1] = 7; tiers[2] = 6;
                  tierCount = 3;
              } else {
                  tiers[0] = 4; tiers[1] = 3; tiers[2] = 2; tiers[3] = 1;
                  tierCount = 4;
              }
          } else {
              // H.264 BP: cap at 1080p. Match GM exactly for landscape.
              if (portrait) {
                  tiers[0] = 7; tiers[1] = 6;
                  tierCount = 2;
              } else {
                  tiers[0] = 3; tiers[1] = 2; tiers[2] = 1;  // 1080p, 720p, 480p
                  tierCount = 3;
              }
          }
          touchWidth = kDims[tiers[0]].w;
          touchHeight = kDims[tiers[0]].h;
          LOGI("Auto SDR: codec=%s tiers=%d portrait=%d",
               useH265 ? "H.265" : "H.264 BP", tierCount, portrait ? 1 : 0);
          for (int i = 0; i < tierCount; ++i) {
              int t = tiers[i];
              advertisedVideoGeometry_.emplace_back(kDims[t].w, kDims[t].h);
              auto* vc = ms->add_video_configs();
              vc->set_codec_resolution(static_cast<VRes>(t));
              vc->set_frame_rate(fps);
              vc->set_density(computeDensity(t));
              vc->set_video_codec_type(selectedVideoCodec);
              applyVideoConfig(vc, t);
          }
          advertisedVideoConfigCount_.store(tierCount);
      } else {
          // Manual mode: single config at the selected resolution and codec.
          // Pick tier by exact W×H match against kDims (supports all 9 enum
          // values). Falls back to landscape 1080p if the requested combo
          // isn't a known AA enum value.
          int tier = 3;  // fallback VIDEO_1920x1080
          for (int i = 1; i <= 9; ++i) {
              if (kDims[i].w == sdrConfig_.videoWidth &&
                  kDims[i].h == sdrConfig_.videoHeight) {
                  tier = i;
                  break;
              }
          }
          auto* vc = ms->add_video_configs();
          vc->set_codec_resolution(static_cast<VRes>(tier));
          advertisedVideoGeometry_.emplace_back(kDims[tier].w, kDims[tier].h);
          vc->set_frame_rate(fps);
          vc->set_density(computeDensity(tier));
          vc->set_video_codec_type(selectedVideoCodec);
          applyVideoConfig(vc, tier);
          advertisedVideoConfigCount_.store(1);
      }
    }

    // ---- Media audio (48kHz stereo) ----


    { auto* svc = response.add_channels();
      svc->set_id(static_cast<int32_t>(aasdk::messenger::ChannelId::MEDIA_SINK_MEDIA_AUDIO));
      auto* ms = svc->mutable_media_sink_service();
      ms->set_available_type(aap_protobuf::service::media::shared::message::MEDIA_CODEC_AUDIO_PCM);
      ms->set_audio_type(aap_protobuf::service::media::sink::message::AUDIO_STREAM_MEDIA);
      ms->set_available_while_in_call(true);
      auto* ac = ms->add_audio_configs();
      ac->set_sampling_rate(48000); ac->set_number_of_bits(16); ac->set_number_of_channels(2);
    }

    // ---- Guidance/Speech audio (16kHz mono) ----
    { auto* svc = response.add_channels();
      svc->set_id(static_cast<int32_t>(aasdk::messenger::ChannelId::MEDIA_SINK_GUIDANCE_AUDIO));
      auto* ms = svc->mutable_media_sink_service();
      ms->set_available_type(aap_protobuf::service::media::shared::message::MEDIA_CODEC_AUDIO_PCM);
      ms->set_audio_type(aap_protobuf::service::media::sink::message::AUDIO_STREAM_GUIDANCE);
      ms->set_available_while_in_call(true);
      auto* ac = ms->add_audio_configs();
      ac->set_sampling_rate(16000); ac->set_number_of_bits(16); ac->set_number_of_channels(1);
    }

    // ---- System audio (16kHz mono) ----
    { auto* svc = response.add_channels();
      svc->set_id(static_cast<int32_t>(aasdk::messenger::ChannelId::MEDIA_SINK_SYSTEM_AUDIO));
      auto* ms = svc->mutable_media_sink_service();
      ms->set_available_type(aap_protobuf::service::media::shared::message::MEDIA_CODEC_AUDIO_PCM);
      ms->set_audio_type(aap_protobuf::service::media::sink::message::AUDIO_STREAM_SYSTEM_AUDIO);
      ms->set_available_while_in_call(true);
      auto* ac = ms->add_audio_configs();
      ac->set_sampling_rate(16000); ac->set_number_of_bits(16); ac->set_number_of_channels(1);
    }

    // NOTE: MEDIA_SINK_TELEPHONY_AUDIO intentionally not advertised — it is
    // dead infrastructure in phone-side AA. See docs/aa-undocumented-features.md.

    // ---- Mic input (16kHz mono) ----
    { auto* svc = response.add_channels();
      svc->set_id(static_cast<int32_t>(aasdk::messenger::ChannelId::MEDIA_SOURCE_MICROPHONE));
      auto* msrc = svc->mutable_media_source_service();
      msrc->set_available_type(aap_protobuf::service::media::shared::message::MEDIA_CODEC_AUDIO_PCM);
      msrc->set_available_while_in_call(true);
      auto* ac = msrc->mutable_audio_config();
      ac->set_sampling_rate(16000); ac->set_number_of_bits(16); ac->set_number_of_channels(1);
    }

    // ---- Sensor channel ----
    { auto* svc = response.add_channels();
      svc->set_id(static_cast<int32_t>(aasdk::messenger::ChannelId::SENSOR));
      namespace ST = aap_protobuf::service::sensorsource::message;
      auto* ss = svc->mutable_sensor_source_service();
      ss->add_sensors()->set_sensor_type(ST::SENSOR_DRIVING_STATUS_DATA);
      if (sdrConfig_.gpsForwarding) {
          ss->add_sensors()->set_sensor_type(ST::SENSOR_LOCATION);
      }
      ss->add_sensors()->set_sensor_type(ST::SENSOR_NIGHT_MODE);
      ss->add_sensors()->set_sensor_type(ST::SENSOR_SPEED);
      ss->add_sensors()->set_sensor_type(ST::SENSOR_GEAR);
      ss->add_sensors()->set_sensor_type(ST::SENSOR_PARKING_BRAKE);
      ss->add_sensors()->set_sensor_type(ST::SENSOR_FUEL);
      ss->add_sensors()->set_sensor_type(ST::SENSOR_ODOMETER);
      ss->add_sensors()->set_sensor_type(ST::SENSOR_ENVIRONMENT_DATA);
      ss->add_sensors()->set_sensor_type(ST::SENSOR_COMPASS);
      ss->add_sensors()->set_sensor_type(ST::SENSOR_ACCELEROMETER_DATA);
      ss->add_sensors()->set_sensor_type(ST::SENSOR_GYROSCOPE_DATA);
      ss->add_sensors()->set_sensor_type(ST::SENSOR_GPS_SATELLITE_DATA);
      ss->add_sensors()->set_sensor_type(ST::SENSOR_RPM);
      ss->add_sensors()->set_sensor_type(ST::SENSOR_VEHICLE_ENERGY_MODEL);

      // Fuel types and EV connector types — required for phone to recognize
      // this as an EV and request sensor type 23 (VehicleEnergyModel).
      // Falls back to ELECTRIC + J1772/COMBO_1 if VHAL data not yet available
      // (matches bridge-mode fallback logic).
      namespace FT = aap_protobuf::service::sensorsource::message;
      if (sdrConfig_.fuelTypes.empty()) {
          ss->add_supported_fuel_types(FT::FUEL_TYPE_ELECTRIC);
      } else {
          for (int ft : sdrConfig_.fuelTypes) {
              ss->add_supported_fuel_types(static_cast<FT::FuelType>(ft));
          }
      }
      const auto connectorDiagnostic =
          openautolink::ev::addSupportedEvConnectors(*ss, sdrConfig_.evConnectorTypes);
      LOGI("%s", connectorDiagnostic.c_str());
      LOGI("SDR sensor: location=%s, %zu fuel types, %zu ev connectors",
           sdrConfig_.gpsForwarding ? "advertised" : "omitted",
           sdrConfig_.fuelTypes.empty() ? 1u : sdrConfig_.fuelTypes.size(),
           sdrConfig_.evConnectorTypes.empty() ? 2u : sdrConfig_.evConnectorTypes.size());
    }

    // ---- Input channel ----
    { auto* svc = response.add_channels();
      svc->set_id(static_cast<int32_t>(aasdk::messenger::ChannelId::INPUT_SOURCE));
      auto* is = svc->mutable_input_source_service();
      for (int kc : {84, 85, 86, 87, 88, 89, 90, 126, 127}) {
          is->add_keycodes_supported(kc);
      }
      auto* ts = is->add_touchscreen();
      ts->set_width(touchWidth);
      ts->set_height(touchHeight);
      ts->set_type(aap_protobuf::service::inputsource::message::CAPACITIVE);
      LOGI("Input touchscreen: %dx%d autoNeg=%d", touchWidth, touchHeight,
           sdrConfig_.autoNegotiate ? 1 : 0);
    }

    // ---- Bluetooth channel ----
    if (!sdrConfig_.btMac.empty()) {
        auto* svc = response.add_channels();
        svc->set_id(static_cast<int32_t>(aasdk::messenger::ChannelId::BLUETOOTH));
        auto* bs = svc->mutable_bluetooth_service();
        bs->set_car_address(sdrConfig_.btMac);
        bs->add_supported_pairing_methods(
            aap_protobuf::service::bluetooth::message::BLUETOOTH_PAIRING_PIN);
        bs->add_supported_pairing_methods(
            aap_protobuf::service::bluetooth::message::BLUETOOTH_PAIRING_NUMERIC_COMPARISON);
    }

    // ---- Navigation Status (IMAGE mode, matches bridge) ----
    { auto* svc = response.add_channels();
      svc->set_id(static_cast<int32_t>(aasdk::messenger::ChannelId::NAVIGATION_STATUS));
      auto* ns = svc->mutable_navigation_status_service();
      ns->set_minimum_interval_ms(500);
      ns->set_type(aap_protobuf::service::navigationstatus::NavigationStatusService::IMAGE);
      auto* img = ns->mutable_image_options();
      img->set_width(256);
      img->set_height(256);
      img->set_colour_depth_bits(32);
    }

    // ---- Media Playback Status ----
    { auto* svc = response.add_channels();
      svc->set_id(static_cast<int32_t>(aasdk::messenger::ChannelId::MEDIA_PLAYBACK_STATUS));
      svc->mutable_media_playback_service();
    }

    // ---- Phone Status ----
    { auto* svc = response.add_channels();
      svc->set_id(static_cast<int32_t>(aasdk::messenger::ChannelId::PHONE_STATUS));
      svc->mutable_phone_status_service();
    }

    // The full fixed catalog exists before optional collision checks/appends.
    if (!sdrConfig_.secondaryOffers.empty()) appendSecondaryVideoServices(response, sdrConfig_.secondaryOffers);
    else appendClusterVideoService(response, sdrConfig_.clusterOffer); // source/test compatibility only
    LOGI("SDR built: %d channels, %d bytes", response.channels_size(),
         static_cast<int>(response.ByteSizeLong()));

    // Debug: dump each channel's key fields
    for (int i = 0; i < response.channels_size(); i++) {
        const auto& ch = response.channels(i);
        if (ch.has_media_sink_service()) {
            const auto& ms = ch.media_sink_service();
            LOGI("  ch[%d] id=%d media_sink: avail_type=%d audio_type=%d "
                 "video_configs=%d audio_configs=%d in_call=%d",
                 i, ch.id(), (int)ms.available_type(),
                 ms.has_audio_type() ? (int)ms.audio_type() : -1,
                 ms.video_configs_size(), ms.audio_configs_size(),
                 (int)ms.available_while_in_call());
            for (int v = 0; v < ms.video_configs_size(); v++) {
                const auto& vc = ms.video_configs(v);
                LOGI("    vc[%d] res=%d fps=%d dpi=%d codec=%d pixel_aspect=%d",
                     v, (int)vc.codec_resolution(), (int)vc.frame_rate(),
                     vc.density(), (int)vc.video_codec_type(),
                     vc.has_pixel_aspect_ratio_e4() ? vc.pixel_aspect_ratio_e4() : 0);
            }
        } else if (ch.has_media_source_service()) {
            LOGI("  ch[%d] id=%d media_source: avail_type=%d", i, ch.id(),
                 (int)ch.media_source_service().available_type());
        } else if (ch.has_sensor_source_service()) {
            LOGI("  ch[%d] id=%d sensor: %d types", i, ch.id(),
                 ch.sensor_source_service().sensors_size());
        } else if (ch.has_input_source_service()) {
            LOGI("  ch[%d] id=%d input: %d keycodes, %d touch", i, ch.id(),
                 ch.input_source_service().keycodes_supported_size(),
                 ch.input_source_service().touchscreen_size());
        } else if (ch.has_navigation_status_service()) {
            LOGI("  ch[%d] id=%d nav_status: interval=%d type=%d", i, ch.id(),
                 ch.navigation_status_service().minimum_interval_ms(),
                 (int)ch.navigation_status_service().type());
        } else {
            LOGI("  ch[%d] id=%d (other service)", i, ch.id());
        }
    }
}

// ============================================================================
// Input forwarding (app Ã¢â€ â€™ phone)
// ============================================================================

void JniSession::sendTouchEvent(int action, int pointerId, float x, float y, int pointerCount)
{
    if (!streaming_ || !inputChannel_) return;
    ioService_->post([this, action, pointerId, x, y, pointerCount]() {
        aap_protobuf::service::inputsource::message::InputReport report;

        auto now = std::chrono::duration_cast<std::chrono::microseconds>(
            std::chrono::steady_clock::now().time_since_epoch()).count();
        report.set_timestamp(static_cast<uint64_t>(now));

        auto* touch = report.mutable_touch_event();
        touch->set_action(
            static_cast<aap_protobuf::service::inputsource::message::PointerAction>(action));
        touch->set_action_index(0);

        auto* ptr = touch->add_pointer_data();
        ptr->set_x(static_cast<uint32_t>(x));
        ptr->set_y(static_cast<uint32_t>(y));
        ptr->set_pointer_id(static_cast<uint32_t>(pointerId));

        auto promise = aasdk::channel::SendPromise::defer(*strand_);
        promise->then([]() {}, [](const auto&) {});
        inputChannel_->sendInputReport(report, std::move(promise));
    });
}

void JniSession::sendMultiTouchEvent(int action, int actionIndex,
    const int* ids, const float* xs, const float* ys, int count,
    int64_t expectedSelection)
{
    if (stopped_ || !streaming_ || !inputChannel_ || count <= 0 ||
        (expectedSelection != 0 && selectedVideoEpoch_.load() != expectedSelection)) return;

    // Copy data for async lambda
    std::vector<int> vIds(ids, ids + count);
    std::vector<float> vXs(xs, xs + count);
    std::vector<float> vYs(ys, ys + count);

    ioService_->post([this, action, actionIndex,
                      vIds = std::move(vIds), vXs = std::move(vXs),
                      vYs = std::move(vYs), expectedSelection]() {
        // Start/stop can overtake a touch already waiting for the writer.
        if (stopped_ || !streaming_ || !inputChannel_ ||
            (expectedSelection != 0 && selectedVideoEpoch_.load() != expectedSelection)) return;
        aap_protobuf::service::inputsource::message::InputReport report;

        auto now = std::chrono::duration_cast<std::chrono::microseconds>(
            std::chrono::steady_clock::now().time_since_epoch()).count();
        report.set_timestamp(static_cast<uint64_t>(now));

        auto* touch = report.mutable_touch_event();
        touch->set_action(
            static_cast<aap_protobuf::service::inputsource::message::PointerAction>(action));
        touch->set_action_index(static_cast<uint32_t>(actionIndex));

        for (size_t i = 0; i < vIds.size(); i++) {
            auto* ptr = touch->add_pointer_data();
            ptr->set_x(static_cast<uint32_t>(vXs[i]));
            ptr->set_y(static_cast<uint32_t>(vYs[i]));
            ptr->set_pointer_id(static_cast<uint32_t>(vIds[i]));
        }

        auto promise = aasdk::channel::SendPromise::defer(*strand_);
        promise->then([]() {}, [](const auto&) {});
        inputChannel_->sendInputReport(report, std::move(promise));
    });
}

void JniSession::sendKeyEvent(int keyCode, bool isDown)
{
    if (!streaming_ || !inputChannel_) {
        nativeDiag(2, "input", "KeyEvent skipped: keycode=" + std::to_string(keyCode) +
                   " down=" + (isDown ? "true" : "false") +
                   " streaming=" + (streaming_ ? "true" : "false") +
                   " inputChannel=" + (inputChannel_ ? "ready" : "null"));
        return;
    }
    auto self = shared_from_this();
    ioService_->post([self, keyCode, isDown]() {
        aap_protobuf::service::inputsource::message::InputReport report;

        auto now = std::chrono::duration_cast<std::chrono::microseconds>(
            std::chrono::steady_clock::now().time_since_epoch()).count();
        report.set_timestamp(static_cast<uint64_t>(now));

        auto* keyEvent = report.mutable_key_event();
        auto* key = keyEvent->add_keys();
        key->set_keycode(static_cast<uint32_t>(keyCode));
        key->set_down(isDown);
        key->set_metastate(0);
        key->set_longpress(false);

        auto promise = aasdk::channel::SendPromise::defer(*self->strand_);
        promise->then(
            [self, keyCode, isDown]() {
                self->nativeDiag(1, "input", "KeyEvent send complete: keycode=" +
                                 std::to_string(keyCode) + " down=" +
                                 (isDown ? "true" : "false"));
            },
            [self, keyCode, isDown](const aasdk::error::Error& e) {
                self->nativeDiag(3, "input", "KeyEvent send failed: keycode=" +
                                 std::to_string(keyCode) + " down=" +
                                 (isDown ? "true" : "false") + " error=" + e.what());
            });
        self->inputChannel_->sendInputReport(report, std::move(promise));
    });
}

bool JniSession::sendKeyPress(int keyCode)
{
    if (!streaming_ || !inputChannel_ || stopped_) {
        nativeDiag(2, "input", "Key press rejected: keycode=" + std::to_string(keyCode) +
                   " streaming=" + (streaming_ ? "true" : "false") +
                   " inputChannel=" + (inputChannel_ ? "ready" : "null") +
                   " stopped=" + (stopped_ ? "true" : "false"));
        return false;
    }

    auto self = shared_from_this();
    ioService_->post([self, keyCode]() {
        if (self->stopped_ || !self->inputChannel_ || !self->strand_) {
            self->nativeDiag(2, "input", "Key press send rejected: keycode=" +
                             std::to_string(keyCode) + " reason=session-not-ready");
            return;
        }
        auto completed = std::make_shared<std::atomic<int>>(0);
        auto failed = std::make_shared<std::atomic<bool>>(false);
        for (bool down : {true, false}) {
            aap_protobuf::service::inputsource::message::InputReport report;
            auto now = std::chrono::duration_cast<std::chrono::microseconds>(
                std::chrono::steady_clock::now().time_since_epoch()).count();
            report.set_timestamp(static_cast<uint64_t>(now));
            auto* key = report.mutable_key_event()->add_keys();
            key->set_keycode(static_cast<uint32_t>(keyCode));
            key->set_down(down);
            key->set_metastate(0);
            key->set_longpress(false);

            auto promise = aasdk::channel::SendPromise::defer(*self->strand_);
            promise->then(
                [self, keyCode, completed, failed]() {
                    const int edges = completed->fetch_add(1) + 1;
                    if (edges == 2 && !failed->load()) {
                        self->nativeDiag(1, "input", "Key press send complete: keycode=" +
                                         std::to_string(keyCode) + " edges=2");
                    }
                },
                [self, keyCode, down, failed](const aasdk::error::Error& e) {
                    failed->store(true);
                    self->nativeDiag(3, "input", "Key press send failed: keycode=" +
                                     std::to_string(keyCode) + " edge=" +
                                     (down ? "down" : "up") + " error=" + e.what());
                });
            self->inputChannel_->sendInputReport(report, std::move(promise));
        }
    });
    return true;
}

void JniSession::sendGpsLocation(double lat, double lon, double alt,
                                  float speed, float bearing, long long timestampMs)
{
    if (!streaming_ || !sensorChannel_) return;
    ioService_->post([this, lat, lon, alt, speed, bearing, timestampMs]() {
        aap_protobuf::service::sensorsource::message::SensorBatch batch;
        auto* gps = batch.add_location_data();
        gps->set_latitude_e7(static_cast<int32_t>(lat * 1e7));
        gps->set_longitude_e7(static_cast<int32_t>(lon * 1e7));
        gps->set_altitude_e2(static_cast<int32_t>(alt * 1e2));
        gps->set_speed_e3(static_cast<int32_t>(speed * 1000));
        gps->set_bearing_e6(static_cast<int32_t>(bearing * 1e6));
        gps->set_timestamp(static_cast<uint64_t>(timestampMs));
        gps->set_accuracy_e3(static_cast<uint32_t>(10 * 1000));

        auto promise = aasdk::channel::SendPromise::defer(*strand_);
        promise->then([]() {}, [](const auto&) {});
        sensorChannel_->sendSensorEventIndication(batch, std::move(promise));
    });
}

void JniSession::sendVehicleSensor(int sensorType, const uint8_t* data, size_t length)
{
    if (!streaming_ || !sensorChannel_) return;
    // sensorType maps to SensorBatch field numbers:
    // Vehicle data is sent as pre-serialized SensorBatch protobuf from Kotlin.
    std::vector<uint8_t> dataCopy(data, data + length);
    ioService_->post([this, sensorType, dataCopy = std::move(dataCopy)]() {
        aap_protobuf::service::sensorsource::message::SensorBatch batch;
        if (batch.ParseFromArray(dataCopy.data(), static_cast<int>(dataCopy.size()))) {
            auto promise = aasdk::channel::SendPromise::defer(*strand_);
            promise->then([]() {}, [](const auto&) {});
            sensorChannel_->sendSensorEventIndication(batch, std::move(promise));
        }
    });
}

void JniSession::sendMicAudio(const uint8_t* data, size_t length)
{
    if (!streaming_ || !micHandler_ || !micHandler_->isOpen()) return;
    std::vector<uint8_t> dataCopy(data, data + length);
    ioService_->post([this, dataCopy = std::move(dataCopy)]() {
        micHandler_->feedAudio(dataCopy.data(), dataCopy.size());
    });
}

void JniSession::requestKeyframe()
{
    if (!streaming_ || !videoChannel_) return;
    ioService_->post([this]() {
        LOGI("Requesting keyframe (VideoFocusIndication)");
        // NOTE: there is no keyframe-request message in the AA protocol. This
        // only re-asserts PROJECTED focus (unsolicited=false); if the phone
        // already holds PROJECTED this is a NO-OP and will NOT force a fresh
        // IDR. Logged so the diagnostic trace shows exactly how many of these
        // went out during a black-video gap (they are effectively inert).
        nativeDiag(2, "vfocus", "us->phone requestKeyframe = re-assert VideoFocusIndication(PROJECTED) "
                   "[protocol no-op; does NOT force IDR]");
        aap_protobuf::service::media::video::message::VideoFocusNotification focus;
        focus.set_focus(aap_protobuf::service::media::video::message::VIDEO_FOCUS_PROJECTED);
        focus.set_unsolicited(false);
        auto promise = aasdk::channel::SendPromise::defer(*strand_);
        promise->then([]() {}, [](const auto&) {});
        videoChannel_->sendVideoFocusIndication(focus, std::move(promise));
    });
}

// ============================================================================
// Typed vehicle sensor methods Ã¢â‚¬â€ each builds SensorBatch and sends
// ============================================================================

void JniSession::sendSpeedSensor(int speedMmPerS)
{
    if (!streaming_ || !sensorChannel_) return;
    ioService_->post([this, speedMmPerS]() {
        aap_protobuf::service::sensorsource::message::SensorBatch batch;
        auto* sd = batch.add_speed_data();
        sd->set_speed_e3(speedMmPerS);
        auto promise = aasdk::channel::SendPromise::defer(*strand_);
        promise->then([]() {}, [](const auto&) {});
        sensorChannel_->sendSensorEventIndication(batch, std::move(promise));
    });
}

void JniSession::sendGearSensor(int gear)
{
    if (!streaming_ || !sensorChannel_) return;
    const auto aaGear = openautolink::sensors::vhalToAaGear(gear);
    if (!aaGear) return;
    ioService_->post([this, aaGear = *aaGear]() {
        aap_protobuf::service::sensorsource::message::SensorBatch batch;
        auto* gd = batch.add_gear_data();
        gd->set_gear(aaGear);
        auto promise = aasdk::channel::SendPromise::defer(*strand_);
        promise->then([]() {}, [](const auto&) {});
        sensorChannel_->sendSensorEventIndication(batch, std::move(promise));
    });
}

void JniSession::sendParkingBrakeSensor(bool engaged)
{
    if (!streaming_ || !sensorChannel_) return;
    ioService_->post([this, engaged]() {
        aap_protobuf::service::sensorsource::message::SensorBatch batch;
        auto* pb = batch.add_parking_brake_data();
        pb->set_parking_brake(engaged);
        auto promise = aasdk::channel::SendPromise::defer(*strand_);
        promise->then([]() {}, [](const auto&) {});
        sensorChannel_->sendSensorEventIndication(batch, std::move(promise));
    });
}

void JniSession::sendNightModeSensor(bool night)
{
    if (!streaming_ || !sensorChannel_) return;
    ioService_->post([this, night]() {
        aap_protobuf::service::sensorsource::message::SensorBatch batch;
        auto* nm = batch.add_night_mode_data();
        nm->set_night_mode(night);
        auto promise = aasdk::channel::SendPromise::defer(*strand_);
        promise->then([]() {}, [](const auto&) {});
        sensorChannel_->sendSensorEventIndication(batch, std::move(promise));
    });
}

void JniSession::sendDrivingStatusSensor(bool moving)
{
    if (!streaming_ || !sensorChannel_) return;
    ioService_->post([this, moving]() {
        aap_protobuf::service::sensorsource::message::SensorBatch batch;
        auto* ds = batch.add_driving_status_data();
        ds->set_status(moving ? 31 : 0);
        auto promise = aasdk::channel::SendPromise::defer(*strand_);
        promise->then([]() {}, [](const auto&) {});
        sensorChannel_->sendSensorEventIndication(batch, std::move(promise));
    });
}

void JniSession::sendFuelSensor(int levelPct, int rangeM, bool lowFuel)
{
    if (!streaming_ || !sensorChannel_) return;
    ioService_->post([this, levelPct, rangeM, lowFuel]() {
        aap_protobuf::service::sensorsource::message::SensorBatch batch;
        auto* fd = batch.add_fuel_data();
        fd->set_fuel_level(levelPct);
        fd->set_range(rangeM);
        fd->set_low_fuel_warning(lowFuel);
        auto promise = aasdk::channel::SendPromise::defer(*strand_);
        promise->then([]() {}, [](const auto&) {});
        sensorChannel_->sendSensorEventIndication(batch, std::move(promise));
    });
}

void JniSession::sendEnergyModelSensor(int batteryLevelWh, int batteryCapacityWh,
    int rangeM, int chargeRateW,
    float drivingWhPerKmOverride, float auxWhPerKmOverride, float aeroCoefOverride,
    float reservePctOverride, int maxChargeWOverride, int maxDischargeWOverride)
{
    if (!streaming_ || !sensorChannel_) {
        logEnergyModelDiagOnce(1u << 0, 1, "outcome=dropped reason=session-not-ready");
        return;
    }
    // Guard: skip if values are invalid (matches bridge-mode logic).
    if (batteryCapacityWh <= 0 || batteryLevelWh <= 0 || rangeM <= 0) {
        logEnergyModelDiagOnce(1u << 1, 1, "outcome=dropped reason=invalid-energy-or-range");
        return;
    }

    ioService_->post([this, batteryLevelWh, batteryCapacityWh, rangeM, chargeRateW,
                      drivingWhPerKmOverride, auxWhPerKmOverride, aeroCoefOverride,
                      reservePctOverride, maxChargeWOverride, maxDischargeWOverride]() {
        aap_protobuf::service::sensorsource::message::SensorBatch batch;
        aap_protobuf::service::sensorsource::message::VehicleEnergyModel vem;

        // Battery config — matches bridge-mode (verified working on real car)
        auto* batt = vem.mutable_battery();
        batt->set_config_id(1);

        batt->mutable_max_capacity()->set_watt_hours(batteryCapacityWh);

        // CRITICAL: Maps reads min_usable_capacity as the CURRENT battery level (Wh)!
        // From AAOS Maps decompile (rah.m33791O): SOC = min_usable_capacity / max_capacity.
        batt->mutable_min_usable_capacity()->set_watt_hours(batteryLevelWh);

        // Reserve = small buffer below which Maps warns "low battery"
        float reservePct = (reservePctOverride >= 0.0f) ? reservePctOverride : 5.0f;
        batt->mutable_reserve_energy()->set_watt_hours(
            static_cast<int>(batteryCapacityWh * (reservePct / 100.0f)));

        batt->set_regen_braking_capable(true);

        // Charge/discharge power — needed for server-side EV routing computation
        // Instantaneous VHAL pack flow is not the vehicle's charging capability.
        // Use a curated/profile override when available, otherwise the existing
        // conservative generic capability.
        int chargePower = maxChargeWOverride > 0 ? maxChargeWOverride : 150000;
        batt->set_max_charge_power_w(chargePower);
        batt->set_max_discharge_power_w(maxDischargeWOverride > 0 ? maxDischargeWOverride : 150000);

        // Energy consumption — derived from car range unless override provided
        auto* cons = vem.mutable_consumption();
        float derivedWhPerKm = (static_cast<float>(batteryLevelWh) /
                                static_cast<float>(rangeM)) * 1000.0f;
        float whPerKm = (drivingWhPerKmOverride >= 0.0f) ? drivingWhPerKmOverride : derivedWhPerKm;
        cons->mutable_driving()->set_rate(whPerKm);
        // The range-derived driving rate already reflects the car's current
        // climate/temperature/drag conditions. Do not add synthetic components
        // on top unless the user selected an independent tuned/profile model.
        cons->mutable_auxiliary()->set_rate(auxWhPerKmOverride >= 0.0f ? auxWhPerKmOverride : 0.0f);
        cons->mutable_aerodynamic()->set_rate(aeroCoefOverride >= 0.0f ? aeroCoefOverride : 0.0f);

        // Charging prefs
        vem.mutable_charging_prefs()->set_mode(1);  // standard

        auto* vemMsg = batch.add_vehicle_energy_model_data();
        *vemMsg = vem;

        auto promise = aasdk::channel::SendPromise::defer(*strand_);
        const auto nowMs = std::chrono::duration_cast<std::chrono::milliseconds>(
            std::chrono::steady_clock::now().time_since_epoch()).count();
        const auto sample = energyModelSampler_.begin(nowMs);
        std::vector<std::string> diagnosticLines;
        if (sample) {
            const auto label = evdiag::prefix(energyModelSampler_.token(), sample);
            // Read the message actually handed to aasdk, never reconstruct bytes
            // from inputs or assert that our legacy-local names are the contract.
            std::string serialized;
            if (vemMsg->SerializeToString(&serialized)) {
                diagnosticLines = evdiag::payloadLines(
                    energyModelSampler_.token(), sample, serialized);
            } else {
                diagnosticLines.push_back(label + " capture=serialization_failed");
            }
            const auto& b = vemMsg->battery();
            const auto& c = vemMsg->consumption();
            diagnosticLines.push_back(label + " wire.1.3.1.current_Wh=" +
                std::to_string(b.min_usable_capacity().watt_hours()) +
                " wire.1.4.1.capacity_Wh=" + std::to_string(b.max_capacity().watt_hours()) +
                " wire.1.1=" + std::to_string(b.config_id()) +
                " wire.1.8.1=" + std::to_string(b.reserve_energy().watt_hours()));
            diagnosticLines.push_back(label + " wire.1.9=" + std::to_string(b.max_charge_power_w()) +
                " wire.1.10=" + std::to_string(b.max_discharge_power_w()) +
                " wire.1.11=" + std::to_string(b.regen_braking_capable()) +
                " wire.12.3=" + std::to_string(vemMsg->charging_prefs().mode()));
            diagnosticLines.push_back(label + " coefficient_units=unresolved wire.2.1.1=" +
                std::to_string(c.driving().rate()) + " wire.2.2.1=" +
                std::to_string(c.auxiliary().rate()) + " wire.2.3.1=" +
                std::to_string(c.aerodynamic().rate()));
            diagnosticLines.push_back(label + " input_not_wire.range_m=" +
                std::to_string(rangeM) + " input_not_wire.pack_flow_W=" +
                std::to_string(chargeRateW));
            // SendPromise::defer(strand) posts both outcomes on this session's IO
            // thread. stop() joins it before DeleteGlobalRef. Weak ownership never
            // looks up the global replacement session or keeps a dead one alive.
            std::weak_ptr<JniSession> weak = shared_from_this();
            promise->then(
                [weak, sample, label] {
                    const auto self = weak.lock();
                    if (!self || self->stopped_) return;
                    if (self->energyModelSampler_.complete(sample, true))
                        self->nativeDiag(1, "vem", label + " outcome=sent transport-complete=true phone-accepted=unknown");
                },
                [weak, sample, label](const aasdk::error::Error&) {
                    const auto self = weak.lock();
                    if (!self || self->stopped_) return;
                    if (self->energyModelSampler_.complete(sample, false))
                        self->nativeDiag(2, "vem", label + " outcome=failed");
                });
        } else {
            promise->then([]() {}, [](const auto&) {});
        }
        sensorChannel_->sendSensorEventIndication(batch, std::move(promise));
        if (sample) {
            nativeDiag(1, "vem", evdiag::prefix(energyModelSampler_.token(), sample) +
                " outcome=queued sent=unknown");
            for (const auto& line : diagnosticLines) nativeDiag(1, "vem", line);
        }
    });
}

void JniSession::sendAccelerometerSensor(int xE3, int yE3, int zE3)
{
    if (!streaming_ || !sensorChannel_) return;
    ioService_->post([this, xE3, yE3, zE3]() {
        aap_protobuf::service::sensorsource::message::SensorBatch batch;
        auto* ad = batch.add_accelerometer_data();
        ad->set_acceleration_x_e3(xE3);
        ad->set_acceleration_y_e3(yE3);
        ad->set_acceleration_z_e3(zE3);
        auto promise = aasdk::channel::SendPromise::defer(*strand_);
        promise->then([]() {}, [](const auto&) {});
        sensorChannel_->sendSensorEventIndication(batch, std::move(promise));
    });
}

void JniSession::sendGyroscopeSensor(int rxE3, int ryE3, int rzE3)
{
    if (!streaming_ || !sensorChannel_) return;
    ioService_->post([this, rxE3, ryE3, rzE3]() {
        aap_protobuf::service::sensorsource::message::SensorBatch batch;
        auto* gd = batch.add_gyroscope_data();
        gd->set_rotation_speed_x_e3(rxE3);
        gd->set_rotation_speed_y_e3(ryE3);
        gd->set_rotation_speed_z_e3(rzE3);
        auto promise = aasdk::channel::SendPromise::defer(*strand_);
        promise->then([]() {}, [](const auto&) {});
        sensorChannel_->sendSensorEventIndication(batch, std::move(promise));
    });
}

void JniSession::sendCompassSensor(int bearingE6, int pitchE6, int rollE6)
{
    if (!streaming_ || !sensorChannel_) return;
    ioService_->post([this, bearingE6, pitchE6, rollE6]() {
        aap_protobuf::service::sensorsource::message::SensorBatch batch;
        auto* cd = batch.add_compass_data();
        cd->set_bearing_e6(bearingE6);
        cd->set_pitch_e6(pitchE6);
        cd->set_roll_e6(rollE6);
        auto promise = aasdk::channel::SendPromise::defer(*strand_);
        promise->then([]() {}, [](const auto&) {});
        sensorChannel_->sendSensorEventIndication(batch, std::move(promise));
    });
}

void JniSession::sendRpmSensor(int rpmE3)
{
    if (!streaming_ || !sensorChannel_) return;
    ioService_->post([this, rpmE3]() {
        aap_protobuf::service::sensorsource::message::SensorBatch batch;
        auto* rd = batch.add_rpm_data();
        rd->set_rpm_e3(rpmE3);
        auto promise = aasdk::channel::SendPromise::defer(*strand_);
        promise->then([]() {}, [](const auto&) {});
        sensorChannel_->sendSensorEventIndication(batch, std::move(promise));
    });
}

// ============================================================================
// Dispatch methods Ã¢â‚¬â€ called by handler classes to fire JNI callbacks
// ============================================================================

void JniSession::dispatchAudioStart(int purpose, int sampleRate, int channels)
{
    if (!cbMethods_.onAudioStart || !callbackRef_) return;
    bool attached;
    JNIEnv* env = getEnv(attached);
    if (env) {
        env->CallVoidMethod(callbackRef_, cbMethods_.onAudioStart,
                            static_cast<jint>(purpose),
                            static_cast<jint>(sampleRate),
                            static_cast<jint>(channels));
    }
    releaseEnv(attached);
}

void JniSession::dispatchAudioStop(int purpose)
{
    if (!cbMethods_.onAudioStop || !callbackRef_) return;
    bool attached;
    JNIEnv* env = getEnv(attached);
    if (env) {
        env->CallVoidMethod(callbackRef_, cbMethods_.onAudioStop,
                            static_cast<jint>(purpose));
    }
    releaseEnv(attached);
}

void JniSession::dispatchAudioFrame(const uint8_t* data, size_t size,
                                     int purpose, int sampleRate, int channels)
{
    if (!cbMethods_.onAudioFrame || !callbackRef_) return;
    bool attached;
    JNIEnv* env = getEnv(attached);
    if (env) {
        jbyteArray jdata = env->NewByteArray(static_cast<jsize>(size));
        env->SetByteArrayRegion(jdata, 0, static_cast<jsize>(size),
                                reinterpret_cast<const jbyte*>(data));
        env->CallVoidMethod(callbackRef_, cbMethods_.onAudioFrame,
                            jdata, static_cast<jint>(purpose),
                            static_cast<jint>(sampleRate),
                            static_cast<jint>(channels));
        env->DeleteLocalRef(jdata);
    }
    releaseEnv(attached);
}

void JniSession::dispatchMicRequest(bool open)
{
    if (!cbMethods_.onMicRequest || !callbackRef_) return;
    bool attached;
    JNIEnv* env = getEnv(attached);
    if (env) {
        env->CallVoidMethod(callbackRef_, cbMethods_.onMicRequest,
                            static_cast<jboolean>(open));
    }
    releaseEnv(attached);
}

void JniSession::dispatchNavStatus(int status)
{
    if (!cbMethods_.onNavigationStatus || !callbackRef_) return;
    bool attached;
    JNIEnv* env = getEnv(attached);
    if (env) {
        env->CallVoidMethod(callbackRef_, cbMethods_.onNavigationStatus,
                            static_cast<jint>(status));
    }
    releaseEnv(attached);
}

void JniSession::dispatchNavTurn(const std::string& maneuver, const std::string& road,
                                  const uint8_t* iconData, size_t iconSize)
{
    if (!cbMethods_.onNavigationTurn || !callbackRef_) return;
    bool attached;
    JNIEnv* env = getEnv(attached);
    if (env) {
        jstring jmaneuver = env->NewStringUTF(maneuver.c_str());
        jstring jroad = env->NewStringUTF(road.c_str());
        jbyteArray jicon = nullptr;
        if (iconData && iconSize > 0) {
            jicon = env->NewByteArray(static_cast<jsize>(iconSize));
            env->SetByteArrayRegion(jicon, 0, static_cast<jsize>(iconSize),
                                    reinterpret_cast<const jbyte*>(iconData));
        }
        env->CallVoidMethod(callbackRef_, cbMethods_.onNavigationTurn,
                            jmaneuver, jroad, jicon);
        env->DeleteLocalRef(jmaneuver);
        env->DeleteLocalRef(jroad);
        if (jicon) env->DeleteLocalRef(jicon);
    }
    releaseEnv(attached);
}

void JniSession::dispatchNavDistance(int distanceMeters, int etaSeconds,
                                     const std::string& displayDistance,
                                     const std::string& displayUnit)
{
    if (!cbMethods_.onNavigationDistance || !callbackRef_) return;
    bool attached;
    JNIEnv* env = getEnv(attached);
    if (env) {
        jstring jdist = displayDistance.empty() ? nullptr : env->NewStringUTF(displayDistance.c_str());
        jstring junit = displayUnit.empty() ? nullptr : env->NewStringUTF(displayUnit.c_str());
        env->CallVoidMethod(callbackRef_, cbMethods_.onNavigationDistance,
                            static_cast<jint>(distanceMeters),
                            static_cast<jint>(etaSeconds),
                            jdist, junit);
        if (jdist) env->DeleteLocalRef(jdist);
        if (junit) env->DeleteLocalRef(junit);
    }
    releaseEnv(attached);
}

void JniSession::dispatchNavFullState(
    const std::string& maneuver, const std::string& road,
    const uint8_t* iconData, size_t iconSize,
    int distanceMeters, int etaSeconds,
    const std::string& displayDistance, const std::string& displayUnit,
    const std::string& lanes, const std::string& cue,
    int roundaboutExitNumber,
    const std::string& currentRoad, const std::string& destination,
    const std::string& etaFormatted, long long timeToArrivalSeconds,
    int destDistanceMeters, const std::string& destDistDisplay,
    const std::string& destDistUnit)
{
    if (!cbMethods_.onNavigationFullState || !callbackRef_) return;
    bool attached;
    JNIEnv* env = getEnv(attached);
    if (env) {
        jstring jmaneuver = maneuver.empty() ? nullptr : env->NewStringUTF(maneuver.c_str());
        jstring jroad = road.empty() ? nullptr : env->NewStringUTF(road.c_str());
        jbyteArray jicon = nullptr;
        if (iconData && iconSize > 0) {
            jicon = env->NewByteArray(static_cast<jsize>(iconSize));
            env->SetByteArrayRegion(jicon, 0, static_cast<jsize>(iconSize),
                                    reinterpret_cast<const jbyte*>(iconData));
        }
        jstring jdisplayDist = displayDistance.empty() ? nullptr : env->NewStringUTF(displayDistance.c_str());
        jstring jdisplayUnit = displayUnit.empty() ? nullptr : env->NewStringUTF(displayUnit.c_str());
        jstring jlanes = lanes.empty() ? nullptr : env->NewStringUTF(lanes.c_str());
        jstring jcue = cue.empty() ? nullptr : env->NewStringUTF(cue.c_str());
        jstring jcurrentRoad = currentRoad.empty() ? nullptr : env->NewStringUTF(currentRoad.c_str());
        jstring jdestination = destination.empty() ? nullptr : env->NewStringUTF(destination.c_str());
        jstring jetaFormatted = etaFormatted.empty() ? nullptr : env->NewStringUTF(etaFormatted.c_str());
        jstring jdestDistDisplay = destDistDisplay.empty() ? nullptr : env->NewStringUTF(destDistDisplay.c_str());
        jstring jdestDistUnit = destDistUnit.empty() ? nullptr : env->NewStringUTF(destDistUnit.c_str());

        env->CallVoidMethod(callbackRef_, cbMethods_.onNavigationFullState,
            jmaneuver, jroad, jicon,
            static_cast<jint>(distanceMeters), static_cast<jint>(etaSeconds),
            jdisplayDist, jdisplayUnit,
            jlanes, jcue, static_cast<jint>(roundaboutExitNumber),
            jcurrentRoad, jdestination, jetaFormatted,
            static_cast<jlong>(timeToArrivalSeconds),
            static_cast<jint>(destDistanceMeters),
            jdestDistDisplay, jdestDistUnit);

        if (jmaneuver) env->DeleteLocalRef(jmaneuver);
        if (jroad) env->DeleteLocalRef(jroad);
        if (jicon) env->DeleteLocalRef(jicon);
        if (jdisplayDist) env->DeleteLocalRef(jdisplayDist);
        if (jdisplayUnit) env->DeleteLocalRef(jdisplayUnit);
        if (jlanes) env->DeleteLocalRef(jlanes);
        if (jcue) env->DeleteLocalRef(jcue);
        if (jcurrentRoad) env->DeleteLocalRef(jcurrentRoad);
        if (jdestination) env->DeleteLocalRef(jdestination);
        if (jetaFormatted) env->DeleteLocalRef(jetaFormatted);
        if (jdestDistDisplay) env->DeleteLocalRef(jdestDistDisplay);
        if (jdestDistUnit) env->DeleteLocalRef(jdestDistUnit);
    }
    releaseEnv(attached);
}

void JniSession::dispatchMediaMetadata(const std::string& title, const std::string& artist,
                                        const std::string& album,
                                        const uint8_t* artData, size_t artSize)
{
    if (!cbMethods_.onMediaMetadata || !callbackRef_) return;
    bool attached;
    JNIEnv* env = getEnv(attached);
    if (env) {
        jstring jtitle = env->NewStringUTF(title.c_str());
        jstring jartist = env->NewStringUTF(artist.c_str());
        jstring jalbum = env->NewStringUTF(album.c_str());
        jbyteArray jart = nullptr;
        if (artData && artSize > 0) {
            jart = env->NewByteArray(static_cast<jsize>(artSize));
            env->SetByteArrayRegion(jart, 0, static_cast<jsize>(artSize),
                                    reinterpret_cast<const jbyte*>(artData));
        }
        env->CallVoidMethod(callbackRef_, cbMethods_.onMediaMetadata,
                            jtitle, jartist, jalbum, jart);
        env->DeleteLocalRef(jtitle);
        env->DeleteLocalRef(jartist);
        env->DeleteLocalRef(jalbum);
        if (jart) env->DeleteLocalRef(jart);
    }
    releaseEnv(attached);
}

void JniSession::dispatchMediaPlayback(int state, long long positionMs)
{
    if (!cbMethods_.onMediaPlayback || !callbackRef_) return;
    bool attached;
    JNIEnv* env = getEnv(attached);
    if (env) {
        env->CallVoidMethod(callbackRef_, cbMethods_.onMediaPlayback,
                            static_cast<jint>(state),
                            static_cast<jlong>(positionMs));
    }
    releaseEnv(attached);
}

void JniSession::dispatchPhoneStatus(int signalStrength, int callState)
{
    if (!cbMethods_.onPhoneStatus || !callbackRef_) return;
    bool attached;
    JNIEnv* env = getEnv(attached);
    if (env) {
        env->CallVoidMethod(callbackRef_, cbMethods_.onPhoneStatus,
                            static_cast<jint>(signalStrength),
                            static_cast<jint>(callState));
    }
    releaseEnv(attached);
}

} // namespace openautolink::jni
