"""Public workflow contracts; stdlib-only, including the actual APK gate."""
import os
from pathlib import Path
import re
import subprocess
import tempfile
import textwrap
import unittest
from zipfile import ZipFile

WORKFLOWS = Path(__file__).resolve().parents[1]
ROOT = WORKFLOWS.parents[1]
CI = (WORKFLOWS / "ci.yml").read_text()
FORK = (WORKFLOWS / "fork-build.yml").read_text()
RELEASE = (WORKFLOWS / "release-apk.yml").read_text()
CAR_APK = "app/build/outputs/apk/release/openautolink-car-"


def run_block(source, step):
    """Extract a literal run block without a YAML dependency on the runner."""
    body = source.split(f"      - name: {step}\n", 1)[1]
    body = re.split(r"\n      - (?:name:|uses:)", body, maxsplit=1)[0]
    match = re.search(r"        run: \|\n((?:          .*\n|\n)+)", body + "\n")
    if not match:
        raise AssertionError(f"No literal run block for {step}")
    return textwrap.dedent(match.group(1))


class PublicWorkflowContracts(unittest.TestCase):
    def test_archived_companion_is_not_in_active_builds_or_workflows(self):
        settings = (ROOT / "settings.gradle.kts").read_text()
        self.assertNotRegex(settings, r'":?companion"')
        for module in ("app", "carplay-lab"):
            self.assertIn(f'include(":{module}")', settings)
        for workflow in sorted((*WORKFLOWS.glob('*.yml'), *WORKFLOWS.glob('*.yaml'))):
            with self.subTest(workflow=workflow.name):
                self.assertNotIn("companion", workflow.name.casefold())
                self.assertNotIn("companion", workflow.read_text().casefold())

    def test_ci_covers_lab_and_workflow_changes(self):
        for trigger in ("carplay-lab/**", ".github/workflows/release-apk.yml",
                        ".github/workflows/tests/**", "gradle.properties", "external/**"):
            self.assertIn(f"- '{trigger}'", CI)
        tasks = run_block(CI, "Run unit tests")
        for module in ("app", "carplay-lab"):
            self.assertIn(f":{module}:testDebugUnitTest", tasks)
            self.assertIn(f"{module}/build/reports/tests/testDebugUnitTest/", CI)
            self.assertIn(f"{module}/build/test-results/testDebugUnitTest/", CI)
        self.assertIn("if: always()", CI)
        self.assertIn("python3 -m unittest discover -s .github/workflows/tests -v", CI)

    def test_fork_build_publishes_only_the_car_bundle(self):
        build = run_block(FORK, "Build signed AAB")
        self.assertIn("./gradlew :app:bundleRelease", build)
        self.assertIn('-PappId="${{ secrets.APP_ID }}"', build)
        release = run_block(FORK, "Create release")
        _, assets = release.rstrip().split('--notes ', 1)
        self.assertEqual(assets.splitlines()[1:], [
            '  "app/build/outputs/bundle/release/openautolink-car-${VERSION}.aab"',
        ])

    def test_ci_bounds_robolectric_worker_memory_without_changing_app_builds(self):
        tasks = run_block(CI, "Run unit tests")
        self.assertIn('--init-script .github/workflows/ci-test-memory.gradle', tasks)
        self.assertIn('--max-workers=1', tasks)
        self.assertIn('-Pkotlin.compiler.execution.strategy=in-process', tasks)
        self.assertIn('-Dorg.gradle.jvmargs=-Xmx1536m -XX:ActiveProcessorCount=2', tasks)
        budget = (WORKFLOWS / 'ci-test-memory.gradle').read_text()
        for setting in ("maxHeapSize = '1024m'", 'maxParallelForks = 1', 'forkEvery = 40',
                        "jvmArgs '-XX:ActiveProcessorCount=2'", 'tasks.withType(Test).configureEach'):
            self.assertIn(setting, budget)
        self.assertIn('robolectric.dependency.repo.url', budget)
        self.assertIn('https://repo.maven.apache.org/maven2', budget)
        self.assertIn('~/.m2/repository/org/robolectric', CI)
        self.assertIn(".github/workflows/ci.yml'", CI)
        self.assertIn(".github/workflows/ci-test-memory.gradle'", CI)
        prefetch = run_block(CI, 'Prefetch Robolectric SDK jars')
        sdk_artifacts = {
            28: '9-robolectric-4913185-2-i7',
            32: '12.1-robolectric-8229987-i7',
            33: '13-robolectric-9030017-i7',
            34: '14-robolectric-10818077-i7',
            35: '15-robolectric-12650502-i7',
        }
        pinned = dict(re.findall(r"'([^']+-robolectric-[^']+-i7) ([0-9a-f]{64})'", prefetch))
        self.assertEqual(set(pinned), set(sdk_artifacts.values()))
        explicit_sdks = set()
        for module in ('app', 'carplay-lab'):
            for source in (WORKFLOWS.parents[1] / module / 'src' / 'test').rglob('*.kt'):
                text = source.read_text()
                for body in re.findall(r'@(?:org\.robolectric\.annotation\.)?Config\s*\((.*?)\)', text, re.S):
                    for values in re.findall(r'\bsdk\s*=\s*\[([^\]]*)\]', body, re.S):
                        explicit_sdks.update(int(value) for value in re.findall(r'\b\d+\b', values))
        self.assertEqual(explicit_sdks, set(sdk_artifacts))
        for version in sdk_artifacts.values():
            self.assertIn(version, prefetch)
        self.assertIn('sha256sum --check --status', prefetch)
        self.assertIn('--retry-all-errors', prefetch)
        self.assertNotIn('repo1.maven.org', CI)
        self.assertNotIn('--init-script .github/workflows/ci-test-memory.gradle', RELEASE)
        self.assertNotIn('continue-on-error', CI)

    def test_public_builds_do_not_inject_private_assets(self):
        for source in (CI, RELEASE):
            executable = "\n".join(line for line in source.splitlines()
                                   if not line.lstrip().startswith("#"))
            self.assertNotRegex(executable, r"-P\s*oalCarPlayMfiAssetsDir")
            self.assertNotIn("ORG_GRADLE_PROJECT_oalCarPlayMfiAssetsDir", executable)
            self.assertNotRegex(executable, r"secrets\.[^ }]*(?:MFI|CARPLAY|IDENTITY)")
        self.assertNotIn("bundleRelease", CI)
        self.assertNotIn("bundleRelease", RELEASE)
        self.assertNotIn("personalization", RELEASE)
        self.assertEqual(set(re.findall(r"secrets\.([A-Z0-9_]+)", RELEASE)), {
            "UPLOAD_KEYSTORE_BASE64", "UPLOAD_KEY_ALIAS", "UPLOAD_KEY_PASSWORD",
            "UPLOAD_STORE_PASSWORD",
        })
        self.assertNotIn("secrets.", CI)

    def test_toolchain_and_native_paths(self):
        for source in (CI, RELEASE):
            self.assertIn("java-version: 17", source)
            for package in ("platforms;android-36", "build-tools;34.0.0", "ndk;28.2.13676358", "cmake;3.22.1"):
                self.assertIn(package, source)
            native = run_block(source, "Download native deps")
            self.assertIn('--repo "$GITHUB_REPOSITORY"', native)
            self.assertIn("-C app/src/main/cpp/", native)
            self.assertIn("third_party/boost/include/boost/asio.hpp", native)
            self.assertIn("third_party/openssl/${ABI}/lib/libssl.a", native)
            self.assertIn("third_party/aasdk/${ABI}/lib/libaasdk.a", native)

    def test_archive_gate_precedes_exact_upload(self):
        gate = RELEASE.index("- name: Verify public APK contains no private CarPlay identity")
        self.assertLess(RELEASE.index("- name: Rename car APK"), gate)
        upload = RELEASE.index("- name: Upload car APK to release")
        self.assertLess(gate, upload)
        upload_step = RELEASE[upload:]
        self.assertIn("fail_on_unmatched_files: true", upload_step)
        self.assertNotIn("continue-on-error:", RELEASE)
        self.assertEqual([line.strip() for line in upload_step.split("        files: |\n", 1)[1].splitlines()], [
            CAR_APK + "${{ steps.tag.outputs.value }}.apk",
        ])
        rename = run_block(RELEASE, "Rename car APK")
        self.assertIn('app/build/outputs/apk/release/app-release.apk', rename)
        self.assertIn(f'"{CAR_APK}${{TAG}}.apk"', rename)
        build = run_block(RELEASE, "Build car app release APK")
        self.assertIn("./gradlew :app:assembleRelease", build)
        self.assertIn("-PoalVersionCode=${{ steps.version.outputs.code }}", build)
        self.assertIn("-PoalVersionName=${{ steps.version.outputs.name }}", build)
        self.assertNotIn("-PoalBuilderUnsigned", build)
        self.assertNotIn("rm -f secrets/upload-key.jks", RELEASE)
        self.assertNotIn("qualify-desktop-aab", RELEASE)

    def apk_gate(self, entries=None, missing=False, corrupt=False):
        entries = entries or ["classes.dex", "assets/public-config.json"]
        gate = run_block(RELEASE, "Verify public APK contains no private CarPlay identity")
        self.assertEqual(gate.count('/apksigner" verify'), 1)
        self.assertIn(f'"{CAR_APK}${{RELEASE_TAG}}.apk"', gate)
        # APK fixtures are deliberately unsigned ZIPs; execute only the real
        # credential scan. Android signature validation requires the SDK.
        script = "python3 - <<'PY'\n" + gate.split("python3 - <<'PY'\n", 1)[1]
        with tempfile.TemporaryDirectory() as tmp:
            apk = Path(tmp) / (CAR_APK + "v0.1.620.apk")
            apk.parent.mkdir(parents=True)
            if corrupt:
                apk.write_bytes(b"not an APK")
            elif not missing:
                with ZipFile(apk, "w") as archive:
                    for entry in entries:
                        archive.writestr(entry, b"synthetic test fixture")
            return subprocess.run(["bash", "-e", "-o", "pipefail", "-c", script],
                                  cwd=tmp, env={**os.environ, "RELEASE_TAG": "v0.1.620"},
                                  text=True, capture_output=True)

    def test_archive_gate_accepts_clean_car_apk(self):
        result = self.apk_gate()
        self.assertEqual(result.returncode, 0, result.stderr)
        self.assertEqual(result.stdout, f"Verified credential-free public APK: {CAR_APK}v0.1.620.apk\n")

    def test_archive_gate_rejects_identity_in_car_apk(self):
        for entry in ("assets/offline-mfi/identity.pk8", "assets/offline-mfi/certificate.p7b",
                      "assets/offline-mfi/", "assets/OFFLINE-MFI/other.bin",
                      "assets\\offline-mfi\\identity.pk8", "assets/identity.pk8",
                      "assets/certificate.p7b"):
            with self.subTest(entry=entry):
                result = self.apk_gate([entry])
                self.assertNotEqual(result.returncode, 0)
                self.assertIn("refusing public upload", result.stderr)
                self.assertNotIn(entry, result.stderr)  # Do not enumerate private files.

    def test_archive_gate_rejects_missing_or_corrupt_car_apk(self):
        for kwargs in ({"missing": True}, {"corrupt": True}):
            with self.subTest(**kwargs):
                self.assertNotEqual(self.apk_gate(**kwargs).returncode, 0)

    def tag_step(self, step, tag):
        script = run_block(RELEASE, step)
        self.assertNotIn("${{", script)
        with tempfile.TemporaryDirectory() as tmp:
            output = Path(tmp) / "output"
            result = subprocess.run(["bash", "-e", "-o", "pipefail", "-c", script],
                                    cwd=tmp, env={**os.environ, "RELEASE_TAG": tag,
                                                  "GITHUB_OUTPUT": str(output)},
                                    text=True, capture_output=True)
            return result, output.read_text() if output.exists() else ""

    def test_tag_input_is_validated_not_evaluated(self):
        result, output = self.tag_step("Resolve release tag", "v0.1.400")
        self.assertEqual(result.returncode, 0, result.stderr)
        self.assertEqual(output, "value=v0.1.400\n")
        for tag in ("", "v0.1.0", "v0.1.0400", "v0.2.1", "v0.1.400\nvalue=other",
                    'v0.1.400\"; exit 0; #', "$(touch injected)"):
            with self.subTest(tag=tag):
                result, output = self.tag_step("Resolve release tag", tag)
                self.assertNotEqual(result.returncode, 0)
                self.assertEqual(output, "")

    def test_separate_template_publication_contract(self):
        path = WORKFLOWS / 'publish-personalization-template.yml'
        self.assertTrue(path.is_file(), 'Missing independent template workflow')
        source = path.read_text()
        self.assertIn('types: [published]', source)
        self.assertIn('workflow_dispatch:', source)
        self.assertIn('cancel-in-progress: false', source)
        self.assertIn('github.event.release.tag_name || inputs.tag', source)
        self.assertNotIn('secrets.', source)
        self.assertNotIn('assembleRelease', source)
        self.assertNotIn('UPLOAD_KEY', source)
        self.assertNotIn('source_preparation', source)
        self.assertIn('ref: refs/tags/${{ steps.tag.outputs.value }}', source)
        self.assertIn('persist-credentials: false', source)
        producer, uploader = source.split('\n  upload:', 1)
        self.assertIn('contents: read', producer)
        self.assertNotIn('contents: write', producer)
        self.assertIn('contents: write', uploader)
        self.assertIn('needs: produce', uploader)
        self.assertNotIn('\n  qualify-desktop-aab:', source)
        self.assertNotIn('qualify-desktop-aab.yml', source)
        self.assertNotIn('uses: ./.github/workflows/', source)
        self.assertIn('--release-id "$RELEASE_ID"', uploader)
        build = run_block(source, 'Build unsigned credential-free personalization AAB')
        self.assertIn('-PappId=com.openautolink.template -PoalBuilderUnsigned=true', build)
        self.assertNotIn('GH_TOKEN', build)
        self.assertIn("python-version: '3.12'", source)
        self.assertIn('java-version: 17', source)
        self.assertIn('a099cfa1543f55593bc2ed16a70a7c67fe54b1747bb7301f37fdfd6d91028e29', source)
        self.assertEqual(run_block(source, 'Download native deps'), run_block(RELEASE, 'Download native deps'))
        self.assertLess(source.index('Preflight clean tag and required publisher tree'), source.index('Set up Android SDK'))
        self.assertIn('python -I -S .publication-tooling/desktop-builder/scripts/publish_template.py', source)
        self.assertIn('python -I -S desktop-builder/scripts/upload_template.py', source)

    def test_desktop_workflows_are_manual_only_and_never_automatically_called(self):
        dormant = ('build-desktop-builder.yml', 'qualify-desktop-aab.yml',
                   'qualify-windows-clean-runtime.yml')
        for name in dormant:
            with self.subTest(workflow=name):
                source = (WORKFLOWS / name).read_text()
                events = source.split('\non:\n', 1)[1].split('\npermissions:', 1)[0]
                self.assertEqual(re.findall(r'^  ([a-z_]+):', events, re.M), ['workflow_dispatch'])
                self.assertIn('\njobs:\n', source, 'Retain optional desktop tooling for future manual use')
        for workflow in WORKFLOWS.glob('*.yml'):
            source = workflow.read_text()
            for name in dormant:
                self.assertNotIn('uses: ./.github/workflows/' + name, source)
        worker = (WORKFLOWS / 'qualify-windows-clean-runtime.yml').read_text()
        self.assertIn("github.event_name == 'workflow_dispatch' && inputs.authorize_disposable_test_acceptance", worker)
        self.assertNotIn("github.event_name == 'push' ||", worker)

    def test_website_refresh_keeps_its_verified_template_success_dependency(self):
        source = (WORKFLOWS / 'refresh-website-template.yml').read_text()
        self.assertIn('workflows: [Publish personalization template]', source)
        self.assertIn("github.event.workflow_run.conclusion == 'success'", source)
        self.assertIn('needs: validate', source)
        self.assertNotIn('qualify-desktop-aab', source)
        for command in ('prepare', 'recheck', 'readback'):
            self.assertIn('website-release/refresh.py ' + command, source)
        self.assertIn('sha256sum --check -', source)
        self.assertIn('python -I -S -m unittest discover -s website-release/tests -v', source)

    def test_historical_tag_without_publisher_fails_explicit_preflight(self):
        path = WORKFLOWS / 'publish-personalization-template.yml'
        self.assertTrue(path.is_file(), 'Missing independent template workflow')
        script = run_block(path.read_text(), 'Preflight clean tag and required publisher tree')
        with tempfile.TemporaryDirectory() as tmp:
            result = subprocess.run(['bash', '-e', '-o', 'pipefail', '-c', script], cwd=tmp,
                                    env={**os.environ, 'RELEASE_TAG': 'v0.1.530'}, text=True, capture_output=True)
        self.assertNotEqual(result.returncode, 0)
        self.assertIn('publisher tree', result.stderr)
        self.assertIn('new release after merge', result.stderr)

    def test_version_code_limit_and_tag_derivation(self):
        for tag, expected in (("v0.1.400", 400), ("v0.1.620", 620), ("v0.1.2100000000", 2100000000)):
            result, output = self.tag_step("Derive version from release tag", tag)
            self.assertEqual(result.returncode, 0, result.stderr)
            self.assertIn(f"code={expected}\n", output)
            self.assertIn(f"name={tag[1:]}\n", output)
        for tag in ("v0.1.2100000001", "v0.1.999999999999999999999999", "v0.2.1"):
            result, output = self.tag_step("Derive version from release tag", tag)
            self.assertNotEqual(result.returncode, 0)
            self.assertEqual(output, "")


if __name__ == "__main__":
    unittest.main()
