#!/usr/bin/env python3
"""Summarize VoiceLatency markers emitted by the OpenAI and ElevenLabs voice paths.

Usage:
    adb logcat -d -s VoiceLatency | python3 android/scripts/voice_latency_report.py
    python3 android/scripts/voice_latency_report.py capture.log [--json]
    python3 android/scripts/voice_latency_report.py --selftest

Both providers emit the same event vocabulary, so the same parser reports both:
    path=<provider> event=<name> t=<monotonic ms> session=<id> [tool=<name>]
"""

import argparse
import json
import re
import sys

LINE_RE = re.compile(r"path=(\w+)\s+event=(\w+)\s+t=(\d+)")
SESSION_RE = re.compile(r"session=(\S*)")
TOOL_RE = re.compile(r"tool=(\S+)")

METRICS = ("speech_end_to_first_text", "speech_end_to_first_audio", "tool_roundtrip")
METRIC_LABELS = {
    "speech_end_to_first_text": "speech_end->first_text",
    "speech_end_to_first_audio": "speech_end->first_audio",
    "tool_roundtrip": "tool_roundtrip",
}


def parse(lines):
    """Return [{path, event, t, session, tool}] in file order for every marker line."""
    events = []
    for line in lines:
        match = LINE_RE.search(line)
        if not match:
            continue
        session = SESSION_RE.search(line)
        tool = TOOL_RE.search(line)
        events.append({
            "path": match.group(1),
            "event": match.group(2),
            "t": int(match.group(3)),
            "session": session.group(1) if session else "",
            "tool": tool.group(1) if tool else None,
        })
    return events


def percentile(values, pct):
    """Nearest-rank percentile over an already-sorted-or-not list of numbers."""
    if not values:
        return None
    ordered = sorted(values)
    rank = max(1, min(len(ordered), -(-pct * len(ordered) // 100)))
    return ordered[rank - 1]


def summarize(values):
    return {
        "n": len(values),
        "p50": percentile(values, 50),
        "p95": percentile(values, 95),
        "max": max(values) if values else None,
        "samples": sorted(values),
    }


def analyze(events):
    """Per path: response latencies, tool roundtrips, and barge-in count."""
    paths = {}
    for event in events:
        path = paths.setdefault(event["path"], {
            "speech_end_to_first_text": [],
            "speech_end_to_first_audio": [],
            "tool_roundtrip": [],
            "tool_roundtrip_by_tool": {},
            "interrupted": 0,
            "sessions": set(),
            "pending_speech_end": None,
            "awaiting_text": False,
            "awaiting_audio": False,
            "open_tools": {},
        })
        if event["session"]:
            path["sessions"].add(event["session"])
        name = event["event"]

        if name == "user_speech_end":
            # A new utterance closes the previous pairing window unconditionally.
            path["pending_speech_end"] = event["t"]
            path["awaiting_text"] = True
            path["awaiting_audio"] = True
        elif name == "agent_first_text":
            if path["awaiting_text"] and path["pending_speech_end"] is not None:
                path["speech_end_to_first_text"].append(event["t"] - path["pending_speech_end"])
                path["awaiting_text"] = False
        elif name == "agent_first_audio":
            if path["awaiting_audio"] and path["pending_speech_end"] is not None:
                path["speech_end_to_first_audio"].append(event["t"] - path["pending_speech_end"])
                path["awaiting_audio"] = False
        elif name == "interrupted":
            path["interrupted"] += 1
        elif name == "tool_start":
            path["open_tools"].setdefault(event["tool"] or "?", []).append(event["t"])
        elif name == "tool_end":
            starts = path["open_tools"].get(event["tool"] or "?")
            if starts:
                delta = event["t"] - starts.pop(0)
                path["tool_roundtrip"].append(delta)
                path["tool_roundtrip_by_tool"].setdefault(event["tool"] or "?", []).append(delta)
        elif name in ("session_start", "session_end"):
            # Session boundaries close any half-open pairing so windows never cross sessions.
            path["pending_speech_end"] = None
            path["awaiting_text"] = False
            path["awaiting_audio"] = False
            path["open_tools"] = {}

    report = {}
    for name, path in paths.items():
        report[name] = {
            "sessions": len(path["sessions"]),
            "interrupted": path["interrupted"],
            "unmatched_tool_starts": sum(len(v) for v in path["open_tools"].values()),
            "metrics": {metric: summarize(path[metric]) for metric in METRICS},
            "tool_roundtrip_by_tool": {
                tool: summarize(values)
                for tool, values in sorted(path["tool_roundtrip_by_tool"].items())
            },
        }
    return report


def fmt(value):
    return "-" if value is None else str(value)


def render(report):
    if not report:
        return "no VoiceLatency markers found\n"
    out = []
    header = f"{'path':<12} {'metric':<24} {'n':>4} {'p50':>8} {'p95':>8} {'max':>8}"
    out.append(header)
    out.append("-" * len(header))
    for path in sorted(report):
        data = report[path]
        for metric in METRICS:
            stats = data["metrics"][metric]
            out.append(
                f"{path:<12} {METRIC_LABELS[metric]:<24} {stats['n']:>4} "
                f"{fmt(stats['p50']):>8} {fmt(stats['p95']):>8} {fmt(stats['max']):>8}"
            )
        out.append(
            f"{path:<12} {'interrupted (count)':<24} {data['interrupted']:>4} "
            f"{'':>8} {'':>8} {'':>8}"
        )
        for tool, stats in data["tool_roundtrip_by_tool"].items():
            label = f"  tool:{tool}"[:24]
            out.append(
                f"{path:<12} {label:<24} {stats['n']:>4} "
                f"{fmt(stats['p50']):>8} {fmt(stats['p95']):>8} {fmt(stats['max']):>8}"
            )
        if data["unmatched_tool_starts"]:
            out.append(
                f"{path:<12} {'unmatched tool_start':<24} "
                f"{data['unmatched_tool_starts']:>4}"
            )
        out.append("")
    out.append("all values in milliseconds (monotonic System.nanoTime deltas)")
    return "\n".join(out) + "\n"


SELFTEST_LINES = """
08-24 10:00:00.000  1000  1000 I VoiceLatency: path=openai event=session_start t=1000 session=
08-24 10:00:00.100  1000  1000 I VoiceLatency: path=openai event=connected t=1200 session=sess_a
08-24 10:00:01.000  1000  1000 I VoiceLatency: path=openai event=user_speech_end t=2000 session=sess_a
08-24 10:00:01.400  1000  1000 I VoiceLatency: path=openai event=agent_first_text t=2400 session=sess_a
08-24 10:00:01.450  1000  1000 I VoiceLatency: path=openai event=agent_first_audio t=2450 session=sess_a
08-24 10:00:03.000  1000  1000 I VoiceLatency: path=openai event=response_noise t=3000 session=sess_a
08-24 10:00:04.000  1000  1000 I VoiceLatency: path=openai event=user_speech_end t=4000 session=sess_a
08-24 10:00:04.200  1000  1000 I VoiceLatency: path=openai event=tool_start t=4100 session=sess_a tool=weather
08-24 10:00:04.900  1000  1000 I VoiceLatency: path=openai event=tool_end t=4800 session=sess_a tool=weather
08-24 10:00:05.000  1000  1000 I VoiceLatency: path=openai event=agent_first_text t=5000 session=sess_a
08-24 10:00:05.100  1000  1000 I VoiceLatency: path=openai event=agent_first_audio t=5100 session=sess_a
08-24 10:00:06.000  1000  1000 I VoiceLatency: path=openai event=interrupted t=6000 session=sess_a
08-24 10:00:07.000  1000  1000 I VoiceLatency: path=openai event=session_end t=7000 session=sess_a
08-24 10:00:10.000  1000  1000 I VoiceLatency: path=eleven event=session_start t=10000 session=
08-24 10:00:10.100  1000  1000 I VoiceLatency: path=eleven event=connected t=10150 session=sess_b
08-24 10:00:11.000  1000  1000 I VoiceLatency: path=eleven event=user_speech_end t=11000 session=sess_b
08-24 10:00:11.200  1000  1000 I VoiceLatency: path=eleven event=agent_first_text t=11200 session=sess_b
08-24 10:00:11.300  1000  1000 I VoiceLatency: path=eleven event=agent_first_audio t=11300 session=sess_b
08-24 10:00:12.000  1000  1000 I VoiceLatency: path=eleven event=user_speech_end t=12000 session=sess_b
08-24 10:00:12.500  1000  1000 I VoiceLatency: path=eleven event=agent_first_text t=12500 session=sess_b
08-24 10:00:13.000  1000  1000 I VoiceLatency: path=eleven event=tool_start t=13000 session=sess_b tool=timer
08-24 10:00:13.100  1000  1000 I VoiceLatency: path=eleven event=tool_start t=13100 session=sess_b tool=weather
08-24 10:00:13.400  1000  1000 I VoiceLatency: path=eleven event=tool_end t=13400 session=sess_b tool=timer
08-24 10:00:13.900  1000  1000 I VoiceLatency: path=eleven event=tool_end t=13900 session=sess_b tool=weather
08-24 10:00:14.000  1000  1000 I VoiceLatency: path=eleven event=interrupted t=14000 session=sess_b
08-24 10:00:14.500  1000  1000 I VoiceLatency: path=eleven event=interrupted t=14500 session=sess_b
08-24 10:00:15.000  1000  1000 I VoiceLatency: path=eleven event=session_end t=15000 session=sess_b
""".strip().splitlines()


def selftest():
    events = parse(SELFTEST_LINES)
    assert len(events) == 27, len(events)
    report = analyze(events)
    assert set(report) == {"openai", "eleven"}, report.keys()

    openai = report["openai"]
    assert openai["metrics"]["speech_end_to_first_text"]["samples"] == [400, 1000]
    assert openai["metrics"]["speech_end_to_first_audio"]["samples"] == [450, 1100]
    assert openai["metrics"]["speech_end_to_first_text"]["p50"] == 400
    assert openai["metrics"]["speech_end_to_first_text"]["max"] == 1000
    assert openai["metrics"]["tool_roundtrip"]["samples"] == [700]
    assert openai["interrupted"] == 1
    assert openai["sessions"] == 1  # blank session= on session_start is not counted
    assert openai["unmatched_tool_starts"] == 0

    eleven = report["eleven"]
    assert eleven["metrics"]["speech_end_to_first_text"]["samples"] == [200, 500]
    # Second utterance produced no first_audio, so only one audio sample is paired.
    assert eleven["metrics"]["speech_end_to_first_audio"]["samples"] == [300]
    assert eleven["metrics"]["tool_roundtrip"]["samples"] == [400, 800]
    assert eleven["tool_roundtrip_by_tool"]["timer"]["samples"] == [400]
    assert eleven["tool_roundtrip_by_tool"]["weather"]["samples"] == [800]
    assert eleven["interrupted"] == 2

    # Unmatched / out-of-window markers must not create bogus samples.
    stray = analyze(parse([
        "path=openai event=agent_first_text t=5 session=x",
        "path=openai event=tool_end t=9 session=x tool=ghost",
        "path=openai event=tool_start t=10 session=x tool=orphan",
    ]))
    assert stray["openai"]["metrics"]["speech_end_to_first_text"]["n"] == 0
    assert stray["openai"]["metrics"]["tool_roundtrip"]["n"] == 0
    assert stray["openai"]["unmatched_tool_starts"] == 1

    assert percentile([1], 95) == 1
    assert percentile(list(range(1, 101)), 95) == 95
    assert percentile([], 50) is None
    assert render({}) == "no VoiceLatency markers found\n"
    assert "speech_end->first_text" in render(report)

    print("selftest ok: parsed both paths, latency pairing and tool roundtrips verified")
    return 0


def main(argv):
    parser = argparse.ArgumentParser(description=__doc__,
                                     formatter_class=argparse.RawDescriptionHelpFormatter)
    parser.add_argument("logfile", nargs="?", help="logcat text file (default: stdin)")
    parser.add_argument("--json", action="store_true", dest="as_json",
                        help="emit the report as JSON instead of a table")
    parser.add_argument("--selftest", action="store_true",
                        help="run built-in checks against synthetic lines and exit")
    args = parser.parse_args(argv)

    if args.selftest:
        return selftest()

    if args.logfile:
        with open(args.logfile, encoding="utf-8", errors="replace") as handle:
            events = parse(handle)
    else:
        events = parse(sys.stdin)

    report = analyze(events)
    if args.as_json:
        print(json.dumps(report, indent=2, sort_keys=True))
    else:
        sys.stdout.write(render(report))
    return 0


if __name__ == "__main__":
    sys.exit(main(sys.argv[1:]))
