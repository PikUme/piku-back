#!/usr/bin/env python3
# 릴리스 이력과 태그를 검증하고 배포 명세를 기록한다.
import argparse
import json
from pathlib import Path
import re
import subprocess
import tempfile

TAG = re.compile(r"v(0|[1-9][0-9]*)\.(0|[1-9][0-9]*)\.(0|[1-9][0-9]*)")
SHA = re.compile(r"[0-9a-f]{40}")
DIGEST = re.compile(r"sha256:[0-9a-f]{64}")
IMAGE = "ghcr.io/pikume/piku-back"


def run(*args):
    return subprocess.check_output(args, text=True).strip()


def require(condition, message):
    if not condition:
        raise ValueError(message)


def version(tag):
    match = TAG.fullmatch(tag)
    require(match is not None, "Expected a stable vX.Y.Z tag")
    components = tuple(map(int, match.groups()))
    require(all(component <= 2_147_483_647 for component in components),
            "Version component exceeds the supported range")
    return components


def ancestor(older, newer):
    result = subprocess.run(["git", "merge-base", "--is-ancestor", older, newer], check=False)
    require(result.returncode in (0, 1), "Cannot establish commit ancestry")
    return result.returncode == 0


def check_manifest(data, tag):
    # 기존 발행 형식도 식별 정보로 이력을 연결한다.
    require(type(data.get("schemaVersion")) is int and data["schemaVersion"] in (1, 2)
            and data.get("version") == tag[1:]
            and data.get("image") == IMAGE, "Previous release manifest identity mismatch")
    require(isinstance(data.get("commit"), str) and SHA.fullmatch(data["commit"])
            and isinstance(data.get("digest"), str) and DIGEST.fullmatch(data["digest"]),
            "Invalid previous release digest or commit")
    if data["schemaVersion"] == 2:
        require(set(data) == {"schemaVersion", "version", "image", "commit", "digest"},
                "Unexpected release manifest fields")


def remote_tag_commit(tag):
    refs = run("git", "ls-remote", "origin", f"refs/tags/{tag}", f"refs/tags/{tag}^{{}}")
    remote = dict(line.split()[::-1] for line in refs.splitlines())
    return remote.get(f"refs/tags/{tag}^{{}}", remote.get(f"refs/tags/{tag}"))


def history(tag, commit, *, new=False):
    current = version(tag)
    require(SHA.fullmatch(commit), "Invalid commit")
    remote = remote_tag_commit(tag)
    if new:
        require(remote is None, "Tag already exists")
    else:
        require(run("git", "rev-parse", f"refs/tags/{tag}^{{commit}}") == commit, "Tag changed")
        require(remote == commit, "Remote tag changed")
    require(ancestor(commit, "origin/dev"), "Commit is outside dev history")
    introduction = run("git", "log", "--format=%H", "--diff-filter=A", "--", "scripts/release/release.py").splitlines()
    require(len(introduction) == 1 and ancestor(introduction[0], commit), "Commit predates release pipeline")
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
    require(remote_tag_commit(previous_tag) == data["commit"], "Previous remote tag and manifest disagree")
    require(ancestor(data["commit"], commit), "Release does not descend from previous release")
    return data


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("command", choices=["check-new", "check", "manifest"])
    parser.add_argument("--tag", required=True)
    parser.add_argument("--commit", required=True)
    parser.add_argument("--digest")
    parser.add_argument("--output", type=Path)
    args = parser.parse_args()
    history(args.tag, args.commit, new=args.command == "check-new")
    if args.command in ("check-new", "check"):
        return
    require(args.digest and DIGEST.fullmatch(args.digest), "Invalid image digest")
    require(args.output is not None, "Output required")
    data = dict(schemaVersion=2, version=args.tag[1:], image=IMAGE, commit=args.commit, digest=args.digest)
    args.output.write_text(json.dumps(data, indent=2) + "\n")


if __name__ == "__main__":
    try:
        main()
    except (ValueError, KeyError, OSError, subprocess.CalledProcessError) as exc:
        raise SystemExit(str(exc)) from exc
