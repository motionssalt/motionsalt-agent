#!/usr/bin/env python3
"""Fake interactive full-screen program used to test the terminal backend.

Behaviour: enters the alternate screen, prints "READY pid=<pid>", then for every input chunk prints
"GOT:<hex>" and for every SIGWINCH prints "SIZE:<cols>x<rows>". 'q' quits with code 7.
Writes its pid to $FAKE_TUI_PIDFILE if set.
"""
import os, signal, sys, termios, tty

def size():
    s = os.get_terminal_size(sys.stdout.fileno())
    return f"{s.columns}x{s.lines}"

def out(text):
    # os.write, not sys.stdout: the SIGWINCH handler can interrupt another write (buffered IO is not reentrant)
    data = text.encode()
    while data:
        n = os.write(1, data)
        data = data[n:]

def main():
    pf = os.environ.get("FAKE_TUI_PIDFILE")
    if pf:
        open(pf, "w").write(str(os.getpid()))
    fd = sys.stdin.fileno()
    old = termios.tcgetattr(fd)
    tty.setraw(fd)
    state = {"redraw": 0}
    def on_winch(*_):
        out(f"\r\nSIZE:{size()}\r\n")
    signal.signal(signal.SIGWINCH, on_winch)
    out("\x1b[?1049h\x1b[2J\x1b[H")
    out(f"READY pid={os.getpid()} size={size()} term={os.environ.get('TERM','')}\r\n")
    try:
        while True:
            try:
                data = os.read(fd, 1024)
            except InterruptedError:
                continue
            if not data:
                break
            out(f"GOT:{data.hex()}\r\n")
            if data == b"q":
                break
    finally:
        out("\x1b[?1049l")
        termios.tcsetattr(fd, termios.TCSADRAIN, old)
    sys.exit(7)

main()
