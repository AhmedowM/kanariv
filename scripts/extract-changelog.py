import os
import sys
from pathlib import Path


def main() -> int:
    raw_tag = os.environ.get("TAG_NAME", "")
    if not raw_tag:
        print("[ERROR] TAG_NAME is not set", file=sys.stderr)
        return 1

    # CHANGELOG headers keep the `v` (`## [v3.0.0-rc2] - DATE`) while tags may or
    # may not carry it -- accept both spellings.
    num = raw_tag.removeprefix("v")
    target_prefixes = (f"## [{num}]", f"## [v{num}]")
    changelog = Path("CHANGELOG.md")

    if not changelog.exists():
        print("[ERROR] CHANGELOG.md not found", file=sys.stderr)
        return 1

    content = changelog.read_text(encoding="utf-8").splitlines()

    notes: list[str] = []
    grabbing = False

    for line in content:
        if line.startswith(target_prefixes):
            grabbing = True
            continue  # Skip the header line itself
        if grabbing and line.startswith("## "):
            break
        if grabbing:
            notes.append(line)

    result = "\n".join(notes).strip()

    if not result:
        print(f"[ERROR] No CHANGELOG section found for version {raw_tag}", file=sys.stderr)
        return 1

    Path("release-notes.md").write_text(result + "\n", encoding="utf-8")
    return 0


if __name__ == "__main__":
    sys.exit(main())
