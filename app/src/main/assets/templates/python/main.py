#!/usr/bin/env python3
"""{{APP_NAME}}: برنامهٔ خط فرمان ساده (قالب آمادهٔ آرمانکس)."""

import argparse
import sys

PERSIAN_DIGITS = str.maketrans("0123456789", "۰۱۲۳۴۵۶۷۸۹")


def to_persian_digits(value) -> str:
    """Convert ASCII digits to Persian digits: 2025 -> ۲۰۲۵."""
    return str(value).translate(PERSIAN_DIGITS)


def greet(name: str, times: int = 1) -> list[str]:
    """Greeting lines, numbered with Persian digits."""
    who = name.strip() or "دوست من"
    return [f"{to_persian_digits(i)}. سلام {who}!" for i in range(1, max(times, 0) + 1)]


def main(argv=None) -> int:
    parser = argparse.ArgumentParser(description="{{APP_NAME}} — برنامهٔ خط فرمان")
    parser.add_argument("name", nargs="?", default="", help="نام برای سلام")
    parser.add_argument("-n", "--times", type=int, default=1, help="چند بار سلام کند")
    args = parser.parse_args(argv)
    for line in greet(args.name, args.times):
        print(line)
    return 0


if __name__ == "__main__":
    sys.exit(main())
