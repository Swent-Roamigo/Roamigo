# AI assistance was used for implementation support.
import argparse
import os
from pathlib import Path
import xml.etree.ElementTree as ET


def first_attempt_failures(reports):
    names = set()
    for report in reports.rglob("*.xml"):
        try:
            root = ET.parse(report).getroot()
        except (ET.ParseError, LookupError, OSError, UnicodeError):
            continue
        for case in root.iter("testcase"):
            if case.find("failure") is None and case.find("error") is None:
                continue
            class_name = case.get("classname")
            method = case.get("name")
            if class_name and method:
                names.add(f"{class_name}.{method}")

    lines = []
    if names:
        lines = ["First-attempt instrumentation failures:", ""]
        for name in sorted(names)[:20]:
            # Entities keep report text from becoming Markdown, HTML, or new lines.
            escaped = "".join(c if c.isalnum() or c == "." else f"&#{ord(c)};" for c in name)
            lines.append(f"- {escaped}")
        if len(names) > 20:
            lines.append(f"- {len(names) - 20} more. See the diagnostic reports for the full list.")
    return "\n".join(lines)


def summary(shard, first, retry, snapshot):
    labels = {"success": "Passed", "failure": "Failed", "cancelled": "Interrupted"}
    first_label = labels.get(first, "Not executed")
    retry_label = labels.get(retry, "Not executed") if first == "failure" else "Not required"

    if first == "success":
        result = "Passed on the first attempt."
    elif first == "failure":
        result = {
            "success": "Passed after retry. The first attempt failed.",
            "failure": "Failed both attempts.",
            "cancelled": "The first attempt failed and the required retry was interrupted.",
        }.get(retry, "The first attempt failed and the required retry was not executed.")
    elif first == "cancelled":
        result = "The first attempt was interrupted."
    else:
        result = "Tests were not executed. Check the shard setup steps for a failure or cancellation."

    lines = [
        f"### Connected tests — Shard {shard}",
        "",
        "| Attempt | Result |",
        "|---|---|",
        f"| First attempt | {first_label} |",
        f"| Retry | {retry_label} |",
        "",
        result,
    ]
    if first == "failure":
        failures = snapshot.read_text(encoding="utf-8").strip() if snapshot.is_file() else ""
        lines += [
            "",
            failures or (
                "No failing Android instrumentation test names could be extracted. "
                "The failure may have occurred outside Android instrumentation, "
                "including in backend tests on shard 0. Check the first-attempt diagnostics."
            ),
            "",
            f"Diagnostics (if uploaded): `connected-test-results-and-firebase-logs-{shard}-first-attempt`",
        ]
    return "\n".join(lines) + "\n"


if __name__ == "__main__":
    parser = argparse.ArgumentParser()
    commands = parser.add_subparsers(dest="command", required=True)
    capture = commands.add_parser("capture")
    capture.add_argument("reports", type=Path)
    render = commands.add_parser("render")
    render.add_argument("shard", type=int)
    render.add_argument("first")
    render.add_argument("retry")
    render.add_argument("snapshot", type=Path)
    args = parser.parse_args()

    if args.command == "capture":
        print(first_attempt_failures(args.reports))
    else:
        with open(os.environ["GITHUB_STEP_SUMMARY"], "a", encoding="utf-8") as output:
            output.write(summary(args.shard, args.first, args.retry, args.snapshot))
