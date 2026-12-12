#!/usr/bin/env python3
"""Fail when published Survey2026 release metadata disagrees across surfaces."""

import argparse
import html.parser
import json
import re
import sys
from pathlib import Path


REQUIRED_PATHS = (
    "repository",
    "source_commit_sha",
    "release_tag",
    "release_url",
    "download_url",
    "apk_name",
    "apk_sha256",
    "signing_cert_sha256",
    "config_files.english.sha256",
    "config_files.swahili.sha256",
    "deployment_status",
    "verified_device",
)


def read_json(path: str) -> dict:
    with open(path, encoding="utf-8") as source:
        return json.load(source)


def value_at(data: dict, path: str):
    value = data
    for component in path.split("."):
        if not isinstance(value, dict) or component not in value:
            raise ValueError(f"missing {path}")
        value = value[component]
    return value


def metadata_from_release_body(body: str) -> dict:
    match = re.search(
        r"<!-- release-metadata:start -->\s*```json\s*(\{.*?\})\s*```\s*<!-- release-metadata:end -->",
        body,
        re.DOTALL,
    )
    if not match:
        raise ValueError("release notes do not contain the release-metadata JSON block")
    return json.loads(match.group(1))


class MetadataScriptParser(html.parser.HTMLParser):
    def __init__(self):
        super().__init__()
        self.in_metadata_script = False
        self.parts = []

    def handle_starttag(self, tag, attrs):
        self.in_metadata_script = tag == "script" and dict(attrs).get("id") == "release-metadata"

    def handle_endtag(self, tag):
        if tag == "script":
            self.in_metadata_script = False

    def handle_data(self, data):
        if self.in_metadata_script:
            self.parts.append(data)


def metadata_from_html(path: str) -> dict:
    parser = MetadataScriptParser()
    parser.feed(Path(path).read_text(encoding="utf-8"))
    if not parser.parts:
        raise ValueError("download page does not contain #release-metadata JSON")
    return json.loads("".join(parser.parts))


def validate_metadata_contract(data: dict, surface: str, errors: list[str]) -> None:
    try:
        status = value_at(data, "deployment_status")
        device = value_at(data, "verified_device")
    except ValueError as error:
        errors.append(f"{surface}: {error}")
        return
    if status == "CI validated":
        if device is not None:
            errors.append(f"{surface}: CI validated requires verified_device: null")
    elif status == "Field validated":
        if not isinstance(device, dict):
            errors.append(f"{surface}: Field validated requires a complete verified_device object")
            return
        for field in ("model", "android_version"):
            value = device.get(field)
            if not isinstance(value, str) or not value.strip() or value.lower() in {"none", "null", "not field-validated"}:
                errors.append(f"{surface}: invalid verified_device.{field}")
        api = device.get("api_level")
        if type(api) is not int or api <= 0:
            errors.append(f"{surface}: invalid verified_device.api_level")
    else:
        errors.append(f"{surface}: unsupported deployment_status {status!r}")


def device_description(device) -> str:
    if device is None:
        return "Not field-validated"
    if not isinstance(device, dict):
        return "Invalid verified device"
    return f"{device.get('model')}, Android {device.get('android_version')} (API {device.get('api_level')})"


class ProvenanceDisplayParser(html.parser.HTMLParser):
    """Read labeled values only in the actual Build provenance section."""

    def __init__(self):
        super().__init__()
        self.sections = []
        self.heading = None
        self.paragraph = None
        self.part = None
        self.values = {"Deployment status:": [], "Verified device:": []}

    def handle_starttag(self, tag, attrs):
        if tag == "section":
            self.sections.append("")
        elif tag == "h2" and self.sections:
            self.heading = ""
        elif tag == "p" and self.sections and self.sections[-1] == "Build provenance":
            self.paragraph = {"label": "", "value": "", "text": ""}
        elif self.paragraph is not None and tag in {"strong", "code"}:
            self.part = "label" if tag == "strong" else "value"

    def handle_endtag(self, tag):
        if tag == "h2" and self.heading is not None:
            self.sections[-1] = " ".join(self.heading.split())
            self.heading = None
        elif tag == "section" and self.sections:
            self.sections.pop()
        elif tag == "p" and self.paragraph is not None:
            label = " ".join(self.paragraph["label"].split())
            if label in self.values:
                value = " ".join(self.paragraph["value"].split())
                # Reject contradictory text beside an otherwise correct code fragment.
                full_text = " ".join(self.paragraph["text"].split())
                self.values[label].append(value if full_text == f"{label} {value}" else None)
            self.paragraph = None
            self.part = None
        elif tag in {"strong", "code"}:
            self.part = None

    def handle_data(self, data):
        if self.heading is not None:
            self.heading += data
        if self.paragraph is not None:
            self.paragraph["text"] += data
            if self.part is not None:
                self.paragraph[self.part] += data


def validate_display(expected: dict, release_body: str, page_html: str, errors: list[str]) -> None:
    wanted = {
        "Deployment status:": expected.get("deployment_status"),
        "Verified device:": device_description(expected.get("verified_device")),
    }
    parser = ProvenanceDisplayParser()
    parser.feed(page_html)
    # What's New may quote older notes. The final source-provenance block owns these labels.
    provenance = release_body.split("<!-- release-metadata:start -->", 1)[0].rsplit("- Source commit SHA:", 1)[-1]
    for label, value in wanted.items():
        if parser.values[label] != [value]:
            errors.append(f"rendered download page: {label} expected {value!r} in Build provenance")
        lines = re.findall(rf"^- {re.escape(label)} (.*)$", provenance, re.MULTILINE)
        if lines != [value]:
            errors.append(f"GitHub Release notes: {label} expected {value!r}")


def compare_metadata(expected: dict, actual: dict, surface: str, errors: list[str]) -> None:
    validate_metadata_contract(actual, surface, errors)
    for path in REQUIRED_PATHS:
        try:
            expected_value = value_at(expected, path)
            actual_value = value_at(actual, path)
        except ValueError as error:
            errors.append(f"{surface}: {error}")
            continue
        if actual_value != expected_value:
            errors.append(
                f"{surface}: {path} expected {expected_value!r}, got {actual_value!r}"
            )


def main() -> int:
    parser = argparse.ArgumentParser()
    parser.add_argument("--expected", required=True)
    parser.add_argument("--release", required=True)
    parser.add_argument("--latest", required=True)
    parser.add_argument("--html", required=True)
    args = parser.parse_args()

    expected = read_json(args.expected)
    release = read_json(args.release)
    latest = read_json(args.latest)
    errors: list[str] = []

    try:
        release_metadata = metadata_from_release_body(release["body"])
    except (KeyError, ValueError, json.JSONDecodeError) as error:
        errors.append(f"GitHub Release: {error}")
        release_metadata = {}
    try:
        page_metadata = metadata_from_html(args.html)
    except (ValueError, json.JSONDecodeError) as error:
        errors.append(f"download page: {error}")
        page_metadata = {}

    page_html = Path(args.html).read_text(encoding="utf-8")
    validate_metadata_contract(expected, "expected metadata", errors)
    validate_display(expected, release.get("body", ""), page_html, errors)

    for surface, metadata in (
        ("GitHub Release notes", release_metadata),
        ("gh-pages/latest.json", latest),
        ("rendered download page", page_metadata),
    ):
        compare_metadata(expected, metadata, surface, errors)

    if release.get("tagName") != expected.get("release_tag"):
        errors.append("GitHub Release API: tagName does not match release_tag")
    if release.get("targetCommitish") != expected.get("source_commit_sha"):
        errors.append("GitHub Release API: targetCommitish does not match source_commit_sha")
    if release.get("url") != expected.get("release_url"):
        errors.append("GitHub Release API: url does not match release_url")
    assets = release.get("assets", [])
    asset = next((item for item in assets if item.get("name") == expected.get("apk_name")), None)
    if asset is None:
        errors.append("GitHub Release API: APK asset is missing")
    elif asset.get("url") != expected.get("download_url"):
        errors.append("GitHub Release API: APK asset URL does not match download_url")

    if errors:
        print("Release parity validation failed:", file=sys.stderr)
        print("\n".join(f"- {error}" for error in errors), file=sys.stderr)
        return 1
    print("Release parity validation passed.")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
