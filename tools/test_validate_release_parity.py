"""Offline contract, display and real workflow-generation regression tests."""

import base64
import copy
import html
import json
import os
from pathlib import Path
import re
import subprocess
import sys
import tempfile
import textwrap
import unittest

import validate_release_parity as parity


ROOT = Path(__file__).resolve().parents[1]


def metadata(field=False):
    repo = "example/survey"
    tag = "build-9-abcdef0"
    return {
        "repository": repo, "source_commit_sha": "abcdef0" + "1" * 33,
        "release_tag": tag, "release_url": f"https://github.com/{repo}/releases/tag/{tag}",
        "download_url": f"https://github.com/{repo}/releases/download/{tag}/survey.apk",
        "apk_name": "survey.apk", "apk_sha256": "a" * 64, "signing_cert_sha256": "b" * 64,
        "config_files": {"english": {"sha256": "c" * 64}, "swahili": {"sha256": "d" * 64}},
        "deployment_status": "Field validated" if field else "CI validated",
        "verified_device": {"model": "Test & Phone", "android_version": "16", "api_level": 36} if field else None,
    }


def release_body(data):
    return (
        f"- Source commit SHA: {data['source_commit_sha']}\n"
        f"- Deployment status: {data['deployment_status']}\n"
        f"- Verified device: {parity.device_description(data.get('verified_device'))}\n\n"
        "<!-- release-metadata:start -->\n```json\n" + json.dumps(data) +
        "\n```\n<!-- release-metadata:end -->\n"
    )


def page(data, device=None, status=None):
    device = parity.device_description(data.get("verified_device")) if device is None else device
    status = data["deployment_status"] if status is None else status
    return (
        '<html><body><section class="config-files"><h2>Build provenance</h2>'
        f'<p><strong>Deployment status:</strong> <code>{html.escape(status)}</code></p>'
        f'<p><strong>Verified device:</strong> <code>{html.escape(device)}</code></p></section>'
        '<script id="release-metadata" type="application/json">' + json.dumps(data) + '</script></body></html>'
    )


def release(data):
    return {"tagName": data["release_tag"], "targetCommitish": data["source_commit_sha"],
            "url": data["release_url"], "assets": [{"name": data["apk_name"], "url": data["download_url"]}],
            "body": release_body(data)}


class ParityTests(unittest.TestCase):
    def check(self, expected, actual_release=None, latest=None, markup=None, valid=True):
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            files = {"expected": expected, "release": release(expected) if actual_release is None else actual_release,
                     "latest": copy.deepcopy(expected) if latest is None else latest}
            args = []
            for key, value in files.items():
                path = root / f"{key}.json"
                path.write_text(json.dumps(value))
                args += [f"--{key}", str(path)]
            path = root / "index.html"
            path.write_text(page(expected) if markup is None else markup)
            result = subprocess.run([sys.executable, str(ROOT / "tools/validate_release_parity.py"), *args, "--html", str(path)], capture_output=True, text=True)
            self.assertEqual(result.returncode, 0 if valid else 1, result.stdout + result.stderr)

    def test_ci_with_explicit_null(self):
        self.check(metadata())

    def test_historical_complete_field_device_and_html_entities(self):
        self.check(metadata(True))

    def test_ci_rejects_device_even_when_all_surfaces_agree(self):
        for device in (metadata(True)["verified_device"], "", {}):
            data = metadata()
            data["verified_device"] = device
            with self.subTest(device=device):
                self.check(data, valid=False)

    def test_field_rejects_null_device(self):
        data = metadata(True)
        data["verified_device"] = None
        self.check(data, valid=False)

    def test_missing_device_is_not_explicit_null(self):
        for field in (False, True):
            data = metadata(field)
            del data["verified_device"]
            with self.subTest(field=field):
                self.check(data, valid=False)

    def test_field_rejects_incomplete_or_invalid_device(self):
        for key in ("model", "android_version", "api_level"):
            data = metadata(True)
            del data["verified_device"][key]
            with self.subTest(key=key):
                self.check(data, valid=False)
        for key, value in (("model", ""), ("android_version", "null"), ("api_level", 0), ("api_level", True), ("api_level", "36")):
            data = metadata(True)
            data["verified_device"][key] = value
            with self.subTest(key=key, value=value):
                self.check(data, valid=False)

    def test_unknown_status_rejected(self):
        data = metadata()
        data["deployment_status"] = "Ready"
        self.check(data, valid=False)

    def test_status_divergence_on_each_surface(self):
        data = metadata()
        other = metadata(True)
        self.check(data, latest=other, valid=False)
        self.check(data, actual_release=release(other), valid=False)
        self.check(data, markup=page(other), valid=False)

    def test_device_divergence_on_each_surface(self):
        data = metadata(True)
        other = copy.deepcopy(data)
        other["verified_device"]["model"] = "Another phone"
        self.check(data, latest=other, valid=False)
        self.check(data, actual_release=release(other), valid=False)
        self.check(data, markup=page(other), valid=False)

    def test_stale_visible_samsung_claim_rejected(self):
        self.check(metadata(), markup=page(metadata(), device="Samsung SM-S731U, Android 16 (API 36)"), valid=False)

    def test_null_or_invalid_device_display_rejected(self):
        for display in ("None", "null", "", "Android (API 0)"):
            with self.subTest(display=display):
                self.check(metadata(), markup=page(metadata(), device=display), valid=False)

    def test_embedded_html_checksum_divergence(self):
        other = metadata()
        other["apk_sha256"] = "e" * 64
        self.check(metadata(), markup=page(other), valid=False)

    def test_stale_device_text_outside_code_in_same_visible_paragraph_rejected(self):
        markup = page(metadata()).replace('Not field-validated</code>', 'Not field-validated</code> Samsung SM-S731U, Android 16 (API 36)')
        self.check(metadata(), markup=markup, valid=False)

    def test_visible_status_must_match(self):
        self.check(metadata(), markup=page(metadata(), status="Field validated"), valid=False)

    def test_incidental_device_text_cannot_satisfy_visible_section(self):
        data = metadata(True)
        markup = page(data, device="Not field-validated")
        markup += "<pre>Test &amp; Phone, Android 16 (API 36)</pre>"
        self.check(data, markup=markup, valid=False)

    def test_labels_outside_provenance_cannot_satisfy_display(self):
        self.check(metadata(), markup=page(metadata()).replace("Build provenance", "What's New"), valid=False)

    def test_duplicate_device_display_rejected(self):
        markup = page(metadata()).replace('</section>', '<p><strong>Verified device:</strong> <code>Samsung</code></p></section>')
        self.check(metadata(), markup=markup, valid=False)

    def test_release_human_metadata_must_match(self):
        data = metadata()
        for old, new in (("- Verified device: Not field-validated", "- Verified device: Samsung"), ("- Deployment status: CI validated", "- Deployment status: Field validated")):
            actual = release(data)
            actual["body"] = actual["body"].replace(old, new)
            self.check(data, actual_release=actual, valid=False)

    def test_missing_required_fields_on_every_surface(self):
        for path in parity.REQUIRED_PATHS:
            other = metadata()
            parent = other
            keys = path.split('.')
            for key in keys[:-1]:
                parent = parent[key]
            del parent[keys[-1]]
            with self.subTest(path=path):
                self.check(metadata(), latest=other, valid=False)
                actual = release(metadata())
                actual["body"] = actual["body"].replace(json.dumps(metadata()), json.dumps(other))
                self.check(metadata(), actual_release=actual, valid=False)
                self.check(metadata(), markup=page(metadata()).replace(json.dumps(metadata()), json.dumps(other)), valid=False)

    def test_artifact_identity_mismatches(self):
        for path in ("apk_sha256", "signing_cert_sha256", "config_files.english.sha256", "config_files.swahili.sha256", "source_commit_sha", "release_url", "download_url", "apk_name", "release_tag"):
            other = metadata()
            parent = other
            keys = path.split('.')
            for key in keys[:-1]:
                parent = parent[key]
            parent[keys[-1]] += "changed"
            with self.subTest(path=path):
                self.check(metadata(), latest=other, valid=False)

    def test_release_api_identity_and_asset_checks(self):
        for key in ("tagName", "targetCommitish", "url"):
            actual = release(metadata())
            actual[key] += "changed"
            self.check(metadata(), actual_release=actual, valid=False)
        for assets in ([], [{"name": "survey.apk", "url": "https://example.invalid/wrong.apk"}]):
            actual = release(metadata())
            actual["assets"] = assets
            self.check(metadata(), actual_release=actual, valid=False)


def workflow_runs():
    source = (ROOT / '.github/workflows/AndroidBuild.yml').read_text()
    result = {}
    for match in re.finditer(r'^      - name: ([^\n]+)\n(.*?)(?=^      - name:|^  [a-z][\w-]*:|\Z)', source, re.M | re.S):
        run = re.search(r'^        run: \|\n((?:          .*\n|\n)+)', match[2], re.M)
        if run:
            result[match[1]] = textwrap.dedent(run[1])
        else:
            inline = re.search(r'^        run: ([^\n]+)', match[2], re.M)
            if inline:
                result[match[1]] = inline[1] + "\n"
    return result


class WorkflowGenerationTests(unittest.TestCase):
    def test_real_generation_paths_and_parity_offline(self):
        runs = workflow_runs()
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            binary = root / 'bin'
            binary.mkdir()
            # Stub only external transports; all metadata/rendering code is the actual workflow.
            (binary / 'curl').write_text('#!/usr/bin/env python3\nimport sys,base64,pathlib\npathlib.Path(sys.argv[sys.argv.index("--output")+1]).write_bytes(base64.b64decode("iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAQAAAC1HAwCAAAAC0lEQVR42mP8/x8AAwMCAO+aX1kAAAAASUVORK5CYII="))\n')
            (binary / 'gh').write_text('#!/bin/sh\nif [ "$2" = view ]; then exit 1; fi\nexit 0\n')
            for script in binary.iterdir():
                script.chmod(0o755)
            data = metadata()
            env = dict(os.environ, PATH=str(binary)+os.pathsep+os.environ['PATH'], RUNNER_TEMP=str(root), GITHUB_REPOSITORY=data['repository'], REPOSITORY=data['repository'], GITHUB_SHA=data['source_commit_sha'], GITHUB_REF_NAME='main', GITHUB_RUN_NUMBER='9', RELEASE_TAG=data['release_tag'], RELEASE_URL=data['release_url'], DOWNLOAD_URL=data['download_url'], APK_NAME=data['apk_name'], APK_SHA256=data['apk_sha256'], SIGNING_CERT_SHA256=data['signing_cert_sha256'], ENGLISH_CONFIG_SHA256=data['config_files']['english']['sha256'], SWAHILI_CONFIG_SHA256=data['config_files']['swahili']['sha256'], STABLE_TAG='', SHORT_SHA='abcdef0', BRANCH='main', RUN_ID='99', RUN_NUMBER='9', SERVER_URL='https://github.com', WHATS_NEW_TITLE_B64=base64.b64encode(b'Test <title>').decode(), WHATS_NEW_BODY_B64=base64.b64encode(b'No field acceptance claimed.').decode())
            for key in ('APK', 'ENGLISH_CONFIG', 'SWAHILI_CONFIG'):
                path = root / key
                path.write_text('synthetic')
                env[key] = str(path)
            for name in ('Publish GitHub Release', 'Generate download page'):
                subprocess.run(['bash', '-eu', '-c', runs[name]], cwd=root, env=env, check=True, capture_output=True, text=True)
            expected_script = runs['Validate GitHub Release, Pages HTML, and latest metadata']
            program = re.search(r"python3 - .*? <<'PY'\n(.*?)\nPY", expected_script, re.S)[1]
            expected_path = root / 'expected.json'
            subprocess.run([sys.executable, '-c', program, str(expected_path)], env=env, check=True)
            expected = json.loads(expected_path.read_text())
            self.assertEqual(expected, data)
            self.assertEqual(json.loads((root/'survey2026-release-metadata.json').read_text()), data)
            latest = json.loads((root/'download-page/latest.json').read_text())
            actual = release(data)
            actual['body'] = (root/'survey2026-release-notes.md').read_text()
            ParityTests().check(expected, actual_release=actual, latest=latest, markup=(root/'download-page/index.html').read_text())
            self.assertNotIn('Samsung', actual['body'])
            self.assertNotIn('Android None', (root/'download-page/index.html').read_text())

    def test_all_embedded_python_and_shell_blocks_compile(self):
        runs = workflow_runs()
        source = (ROOT / '.github/workflows/AndroidBuild.yml').read_text()
        self.assertEqual(len(runs), len(re.findall(r'^        run:', source, re.M)))
        self.assertIn('Run JVM unit tests', runs)
        self.assertIn('Publish GitHub Release', runs)
        for name, source in runs.items():
            shell = re.sub(r'\$\{\{.*?\}\}', 'synthetic', source)
            result = subprocess.run(['bash', '-n'], input=shell, text=True, capture_output=True)
            self.assertEqual(result.returncode, 0, name + result.stderr)
            for index, program in enumerate(re.findall(r"<<'PY'\n(.*?)\nPY", source, re.S)):
                compile(program, f'{name}:{index}', 'exec')


if __name__ == '__main__':
    unittest.main()
