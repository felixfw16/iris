"""Runs testcases.json against the agent (pipeline_server.py must be running on :8791).

python demo/deteksi/run_tests.py [ID ...]

Prints one line per case (route, steps, seconds, PASS/FAIL, answer) and writes build/agent_tests.csv.
Manual cases (real photos) are listed for the person running the evaluation, not run.
"""
from pathlib import Path
import base64
import csv
import json
import sys
import time
import urllib.request

HERE = Path(__file__).resolve().parent
ROOT = HERE.parents[1]


def run(case):
    image = base64.b64encode((HERE / case["image"]).read_bytes()).decode()
    request = urllib.request.Request("http://127.0.0.1:8791/agent", json.dumps({"query": case["query"], "image_b64": image}).encode(),
                                     {"Content-Type": "application/json"})
    plan, steps, answer, error, started = None, [], "", None, time.monotonic()
    for line in urllib.request.urlopen(request, timeout=900):
        event = json.loads(line)
        if event["type"] == "route":
            plan = event["plan"]
        elif event["type"] == "decision":
            steps.append(event["action"].get("action", "?"))
        elif event["type"] == "answer":
            answer = event["text"]
        elif event["type"] == "error":
            error = event["message"]
    return plan, steps, answer, error, time.monotonic() - started


def check(case, plan, answer, error):
    expect, text, problems = case["expect"], answer.lower(), []
    if error:
        problems.append(f"error: {error}")
    if expect.get("plan") and plan != expect["plan"]:
        problems.append(f"rute {plan} (harus {expect['plan']})")
    for group in expect.get("all", []):
        if not any(word.lower() in text for word in group):
            problems.append("tidak menyebut " + " / ".join(group))
    for word in expect.get("none", []):
        if word.lower() in text:
            problems.append(f"menyebut '{word}'")
    return problems


if __name__ == "__main__":
    cases = json.loads((HERE / "testcases.json").read_text(encoding="utf-8"))["cases"]
    wanted = set(sys.argv[1:])
    rows, passed, total = [], 0, 0
    for case in cases:
        if wanted and case["id"] not in wanted:
            continue
        if case.get("manual"):
            print(f"{case['id']:3} MANUAL  \"{case['query']}\" | {case['setup']} | harapan: {case['expect_text']}")
            continue
        plan, steps, answer, error, seconds = run(case)
        problems = check(case, plan, answer, error)
        total += 1
        passed += not problems
        verdict = "PASS" if not problems else "FAIL"
        print(f"{case['id']:3} {verdict}  {seconds:5.1f} s  {plan:<13} {'→'.join(steps):<40} {answer}")
        for problem in problems:
            print(f"          - {problem}")
        rows.append([case["id"], case["group"], case["query"], plan, " > ".join(steps), f"{seconds:.1f}", verdict, answer, "; ".join(problems)])
    if total:
        print(f"\n{passed}/{total} lulus")
        out = ROOT / "build/agent_tests.csv"
        out.parent.mkdir(exist_ok=True)
        with out.open("w", newline="", encoding="utf-8") as handle:
            writer = csv.writer(handle)
            writer.writerow(["id", "grup", "pertanyaan", "rute", "langkah", "detik", "hasil", "jawaban", "masalah"])
            writer.writerows(rows)
        print(f"hasil: {out}")
