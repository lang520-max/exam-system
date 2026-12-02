#!/usr/bin/env python3
"""Build the reviewed import packages from the source JSON and confirmed matches."""

import argparse
import csv
import json
import re
from collections import Counter
from pathlib import Path


ROOT = Path(__file__).resolve().parents[1]
REVIEW = ROOT / "reviewed"
ID_PATTERN = re.compile(r"\[((?:GK|YY|JS)-\d{4}|[MEC]\d{3})\]")


def question_id(question):
    match = ID_PATTERN.search(question["content"])
    if match is None:
        raise ValueError("Missing question ID: " + question["content"][:80])
    return match[1]


def source_ids(packages):
    subjects = {}
    for package in packages.values():
        subject = package["bank"]["subject"]
        for exam in package["exams"]:
            for question in exam["questions"]:
                code = question_id(question)
                if code in subjects:
                    raise ValueError(f"Duplicate source ID: {code}")
                subjects[code] = subject
    return subjects


def read_exclusions(subjects):
    assigned = set()
    excluded = set()
    with (REVIEW / "groups.csv").open(encoding="utf-8", newline="") as file:
        for row in csv.DictReader(file):
            keep = row["keep"]
            variants = row["exclude"].split()
            members = [keep, *variants]
            if not variants or not row["reason"].strip() or len(set(members)) != len(members):
                raise ValueError(f"Incomplete or invalid group: {keep}")
            for code in members:
                if code not in subjects or code in assigned or subjects[code] != subjects[keep]:
                    raise ValueError(f"Unknown, repeated or mixed-subject ID: {code}")
                assigned.add(code)
            excluded.update(variants)
    return excluded


def filtered_exams(exams, excluded):
    kept_exams = []
    for exam in exams:
        questions = [q for q in exam["questions"] if question_id(q) not in excluded]
        if not questions:
            continue
        if len(questions) == len(exam["questions"]):
            kept_exams.append(exam)
            continue

        new_exam = dict(exam, questions=questions)
        new_exam["title"] += "（去重版）"
        new_exam["description"] = (
            f"查重后保留 {len(questions)} 道，题号和原题分值见卷内题目。"
        )
        new_exam.pop("passScore", None)  # Apply the importer's default to the new score total.
        kept_exams.append(new_exam)
    return kept_exams


def build(check):
    packages = {
        path: json.loads(path.read_text(encoding="utf-8"))
        for path in sorted((ROOT / "import").rglob("*-import.json"))
    }
    subjects = source_ids(packages)
    excluded = read_exclusions(subjects)
    output = {}
    manifest = []
    exam_count = 0
    for path, package in packages.items():
        exams = filtered_exams(package["exams"], excluded)
        if not exams:
            continue
        exam_count += len(exams)
        if exams != package["exams"]:
            path = REVIEW / "import" / path.relative_to(ROOT / "import")
            output[path] = json.dumps(dict(package, exams=exams), ensure_ascii=False, indent=2) + "\n"
        manifest.append(path.relative_to(ROOT).as_posix())

    output[REVIEW / "import-files.txt"] = "\n".join(manifest) + "\n"
    obsolete = set((REVIEW / "import").rglob("*-import.json")) - set(output)
    if check:
        stale = [path for path, content in output.items()
                 if not path.is_file() or path.read_bytes() != content.encode("utf-8")]
        if stale or obsolete:
            raise SystemExit("Import files are out of date: " + ", ".join(
                str(path.relative_to(ROOT)) for path in sorted(set(stale) | obsolete)
            ))
    else:
        for path, content in output.items():
            path.parent.mkdir(parents=True, exist_ok=True)
            path.write_bytes(content.encode("utf-8"))
        for path in obsolete:
            path.unlink()

    counts = Counter(subject for code, subject in subjects.items() if code not in excluded)
    print(f"From {len(subjects)} questions, excluded {len(excluded)} known variants.")
    print(f"Kept {sum(counts.values())} questions in {len(manifest)} packages and {exam_count} drafts.")
    for subject, count in counts.items():
        print(f"{subject}: {count}")


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--check", action="store_true", help="verify checked-in files")
    build(parser.parse_args().check)
