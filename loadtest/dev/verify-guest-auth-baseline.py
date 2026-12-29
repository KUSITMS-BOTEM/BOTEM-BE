#!/usr/bin/env python3
"""Check that the test-only baseline matches the recorded Git revision."""
from pathlib import Path
import subprocess

for source, copy in (
    ("GuestContributionService", "BaselineGuestContributionService"),
    ("GuestContributionPasswordVerifier", "BaselineGuestContributionPasswordVerifier"),
):
    path = f"src/main/kotlin/com/botem/domain/funding/service/{source}.kt"
    original = subprocess.run(["git", "show", f"657fce0:{path}"], capture_output=True, text=True, check=True).stdout
    original = original.replace(
        "package com.botem.domain.funding.service",
        "// 657fce0에서 인증 전 경로를 비교하기 위한 테스트 전용 원본 복사본이다.\n"
        "package benchmark.guest\n\nimport com.botem.domain.funding.service.*",
        1,
    ).replace(f"class {source}(", f"class {copy}(", 1)
    if source == "GuestContributionService":
        original = original.replace(
            "private val passwordVerifier: GuestContributionPasswordVerifier",
            "private val passwordVerifier: BaselineGuestContributionPasswordVerifier",
            1,
        )
    actual = Path(f"src/test/kotlin/benchmark/guest/{copy}.kt").read_text()
    if actual != original:
        raise SystemExit(f"baseline differs from 657fce0: {copy}")
    print(f"{copy}: matches 657fce0 after documented renames")
