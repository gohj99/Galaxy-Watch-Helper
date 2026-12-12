"""Decide release publication without preventing builds of an existing version."""
import json
import os
from pathlib import Path
import re
import subprocess


GRADLE_FILE = "app/build.gradle.kts"


def version_from_source(source):
    names = re.findall(r'^\s*versionName\s*=\s*"([0-9A-Za-z][0-9A-Za-z._+-]*)"\s*$', source, re.MULTILINE)
    codes = re.findall(r'^\s*versionCode\s*=\s*([0-9]+)\s*$', source, re.MULTILINE)
    if len(names) != 1 or len(codes) != 1:
        raise ValueError("Expected one literal versionName and versionCode in " + GRADLE_FILE)
    code = int(codes[0])
    if not 0 < code <= 2100000000:
        raise ValueError("versionCode is outside Android's supported range")
    return names[0], code


def release_conflict(repository, version_name, version_code):
    # Inspect actual Releases, including older versions and all API pages. A tag
    # alone has no versionCode; read its exact source rather than guessing it.
    result = subprocess.run(
        ["gh", "api", "--paginate", "--slurp", f"repos/{repository}/releases?per_page=100"],
        check=True, capture_output=True, text=True, encoding="utf-8",
    )
    for page in json.loads(result.stdout):
        for release in page:
            tag = release["tag_name"]
            if tag in (version_name, "v" + version_name):
                return f"Release {tag} already uses versionName {version_name}"
            source = subprocess.run(
                ["git", "show", f"refs/tags/{tag}:{GRADLE_FILE}"],
                check=True, capture_output=True, text=True, encoding="utf-8",
            ).stdout
            old_name, old_code = version_from_source(source)
            if old_name == version_name:
                return f"Release {tag} already uses versionName {version_name}"
            if old_code == version_code:
                return f"Release {tag} already uses versionCode {version_code}"
    return None


def main():
    version_name, version_code = version_from_source(Path(GRADLE_FILE).read_text(encoding="utf-8"))
    tag = "v" + version_name
    conflict = release_conflict(os.environ["GITHUB_REPOSITORY"], version_name, version_code)
    # Preserve an existing tag even if its Release has been removed.
    if conflict is None and subprocess.run(
        ["git", "show-ref", "--verify", "--quiet", "refs/tags/" + tag], check=False,
    ).returncode == 0:
        conflict = f"Tag {tag} already exists"
    should_release = "false" if conflict else "true"
    with open(os.environ["GITHUB_OUTPUT"], "a", encoding="utf-8") as output:
        output.write(f"tag={tag}\nversion_name={version_name}\nversion_code={version_code}\nshould_release={should_release}\n")
    if conflict:
        print(conflict + ". Building and uploading an Actions artifact; existing Releases stay unchanged.")
    else:
        print(f"New release version: {version_name} (code {version_code}).")


if __name__ == "__main__":
    main()
