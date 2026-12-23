#!/usr/bin/env python3
"""정식 버전 태그가 가리키는 커밋이 이전 릴리스의 이력을 잇는지 확인한다.
검증한 커밋과 이미지 정보를 deployment.json으로 기록한다."""

import argparse
import json
from pathlib import Path
import re
import subprocess
import tempfile
import zlib

TAG = re.compile(r"v(0|[1-9][0-9]*)\.(0|[1-9][0-9]*)\.(0|[1-9][0-9]*)")
SHA = re.compile(r"[0-9a-f]{40}")
IMAGE = "ghcr.io/pikume/piku-back"
DEPLOYER_VERSION = "2.0.0"


def run(*args):
    return subprocess.check_output(args, text=True).strip()


def require(condition, message):
    if not condition:
        raise ValueError(message)


def version(tag):
    match = TAG.fullmatch(tag)
    require(match is not None, "Expected a stable vX.Y.Z tag")
    return tuple(map(int, match.groups()))


def ancestor(older, newer):
    result = subprocess.run(["git", "merge-base", "--is-ancestor", older, newer], check=False)
    require(result.returncode in (0, 1), "Cannot establish commit ancestry")
    return result.returncode == 0


def migrations(directory):
    result = []
    require(not directory.is_symlink(), "Migration directory must not be a symlink")
    for path in directory.rglob("*"):
        require(not path.is_symlink(), "Migration paths must not be symlinks")
        if not path.is_file() or path.suffix.lower() != ".sql":
            continue
        match = re.fullmatch(r"V([0-9]+)__.+\.sql", path.name)
        require(match is not None, f"Unsupported migration filename: {path.name}")
        # Flyway calculates CRC32 over UTF-8 lines without line terminators.
        content = path.read_bytes().decode("utf-8-sig")
        checksum = zlib.crc32("".join(re.split(r"\r\n|\r|\n", content)).encode("utf-8"))
        result.append({"version": match.group(1), "checksum": checksum if checksum < 2**31 else checksum - 2**32})
    result.sort(key=lambda item: int(item["version"]))
    require(result and len({int(item["version"]) for item in result}) == len(result), "Missing or duplicate migrations")
    return result


def check_manifest(data, tag):
    require(data["schemaVersion"] == 1 and data["version"] == tag[1:] and data["image"] == IMAGE,
            "Previous release manifest identity mismatch")
    require(SHA.fullmatch(data["commit"]) and re.fullmatch(r"sha256:[0-9a-f]{64}", data["digest"]),
            "Invalid previous release digest or commit")
    # Older manifests are accepted only as release history; they cannot authorize automatic replacement.
    require(data["minimumDeployerVersion"] in ("1.0.0", DEPLOYER_VERSION)
            and data["deploymentMode"] in ("AUTO", "MAINTENANCE"),
            "Unsupported previous manifest")
    require(isinstance(data["migrations"], list) and data["migrations"], "Invalid previous migrations")


def history(tag, commit):
    current = version(tag)
    require(SHA.fullmatch(commit), "Invalid commit")
    require(run("git", "rev-parse", f"refs/tags/{tag}^{{commit}}") == commit, "Tag changed")
    refs = run("git", "ls-remote", "origin", f"refs/tags/{tag}", f"refs/tags/{tag}^{{}}")
    remote = dict(line.split()[::-1] for line in refs.splitlines())
    require(remote.get(f"refs/tags/{tag}^{{}}", remote.get(f"refs/tags/{tag}")) == commit, "Remote tag changed")
    require(ancestor(commit, "origin/dev"), "Tag is outside dev history")
    introduction = run("git", "log", "--format=%H", "--diff-filter=A", "--", "scripts/release/release.py").splitlines()
    require(len(introduction) == 1 and ancestor(introduction[0], commit), "Tag predates release pipeline")
    releases = json.loads(run("gh", "api", "--paginate", "--slurp", "repos/{owner}/{repo}/releases"))
    require(not any(r["tag_name"] == tag for page in releases for r in page), "Release or draft already exists")
    stable = [r for page in releases for r in page
              if not r["draft"] and not r["prerelease"] and TAG.fullmatch(r["tag_name"])]
    require(all(version(r["tag_name"]) < current for r in stable), "Version is already published or older")
    if not stable:
        return None
    previous = max(stable, key=lambda r: version(r["tag_name"]))
    require(previous.get("immutable") is True, "Previous stable release is not immutable")
    previous_tag = previous["tag_name"]
    with tempfile.TemporaryDirectory() as temp:
        subprocess.run(["gh", "release", "download", previous_tag, "--pattern", "deployment.json", "--dir", temp], check=True)
        data = json.loads((Path(temp) / "deployment.json").read_text())
    check_manifest(data, previous_tag)
    require(run("git", "rev-parse", f"refs/tags/{previous_tag}^{{commit}}") == data["commit"],
            "Previous release tag and manifest disagree")
    require(ancestor(data["commit"], commit), "Release does not descend from previous release")
    return data


def deployment_mode(previous, current):
    compatible = (previous and previous["minimumDeployerVersion"] == DEPLOYER_VERSION
                  and previous["migrations"] == current)
    return "AUTO" if compatible else "MAINTENANCE"


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("command", choices=["check", "manifest"])
    parser.add_argument("--tag", required=True)
    parser.add_argument("--commit", required=True)
    parser.add_argument("--digest")
    parser.add_argument("--output", type=Path)
    args = parser.parse_args()
    previous = history(args.tag, args.commit)
    if args.command == "check":
        return
    require(args.digest and re.fullmatch(r"sha256:[0-9a-f]{64}", args.digest), "Invalid image digest")
    require(args.output is not None, "Output required")
    current = migrations(Path("src/main/resources/db/migration"))
    mode = deployment_mode(previous, current)
    data = dict(schemaVersion=1, version=args.tag[1:], image=IMAGE, digest=args.digest,
                commit=args.commit, minimumDeployerVersion=DEPLOYER_VERSION, deploymentMode=mode, migrations=current)
    args.output.write_text(json.dumps(data, indent=2) + "\n")


if __name__ == "__main__":
    try:
        main()
    except (ValueError, KeyError, OSError, subprocess.CalledProcessError) as exc:
        raise SystemExit(str(exc)) from exc
