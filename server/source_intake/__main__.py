#!/usr/bin/env python3
"""``python3 -m server.source_intake`` 入口。"""

import sys

from .cli import main

if __name__ == "__main__":
    sys.exit(main())
