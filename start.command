#!/bin/sh
# macOS 双击运行；Linux 在终端执行 ./start.command
cd "$(dirname "$0")" && exec python3 -m ticket_helper
