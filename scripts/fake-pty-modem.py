#!/usr/bin/env python3
"""A scripted fake USR modem on a pseudo-terminal, for running modem4s over the real serial path (serial4s) without hardware.

  python3 -I scripts/fake-pty-modem.py [ring_after_s=2]

Prints `PORT <path>` first (give that path to the program under test), then a timestamped line for every command it receives
and a summary when a voice session ends. It rings (RING every 3 s) until AT+VLS=1, answers every AT command with OK, enters
CONNECT for AT+VRX / AT+VTX / AT+VTR, sends 16-bit noise-free audio (DLE-shielded) at 8 kB/s while receiving, counts the audio it is
sent while transmitting, and leaves a receive on DLE ! only, and transmit and duplex on DLE ETX only (the real modem ignores the other
codes and keeps streaming), with the trailing audio and a bare OK, as the USR5637 does.
Ctrl-C stops it. It checks the host's serial handling; it says nothing about the real modem."""
import os, pty, select, sys, time, tty

ring_after = float(sys.argv[1]) if len(sys.argv) > 1 else 2.0
master, slave = pty.openpty()
tty.setraw(master)
print("PORT", os.ttyname(slave), flush=True)
t0 = time.monotonic()
def log(msg): print(f"[{time.monotonic() - t0:6.2f}s] {msg}", flush=True)

buf, mode, ringing, t_ring = b"", "cmd", True, t0 + ring_after
tx_bytes, rx_sent, mode_start = 0, 0, 0.0
next_audio = 0.0
def send(b): os.write(master, b)
def leave(code):
    global mode, buf, tx_bytes, rx_sent
    dur = time.monotonic() - mode_start
    log(f"left {mode} on {code!r}: host sent {tx_bytes} B of audio, we sent {rx_sent} B in {dur:.2f} s")
    if mode in ("VRX", "VTR"): send(b"\x01\x02\x03\x04")          # the last audio before the OK
    send(b"\r\nOK\r\n"); mode, buf, tx_bytes, rx_sent = "cmd", b"", 0, 0

try:
    while True:
        now = time.monotonic()
        if ringing and now >= t_ring and mode == "cmd":
            send(b"\r\nRING\r\n"); t_ring = now + 3.0; log("RING")
        if mode in ("VRX", "VTR") and now >= next_audio:                  # 20 ms of 16-bit audio: 320 bytes, never 0x10
            send(bytes((0x20 + (i % 16)) for i in range(320))); rx_sent += 320; next_audio += 0.02
        r, _, _ = select.select([master], [], [], 0.005)
        if r:
            try: buf += os.read(master, 8192)
            except OSError: continue
        if mode == "cmd":
            while b"\r" in buf:
                line, buf = buf.split(b"\r", 1)
                cmd = line.decode(errors="replace").strip()
                if not cmd: continue
                log(f"cmd {cmd}")
                if cmd in ("AT+VRX", "AT+VTX", "AT+VTR"):
                    send(b"\r\nCONNECT\r\n"); mode, mode_start, next_audio = cmd[-3:], time.monotonic(), time.monotonic()
                    tx_bytes = rx_sent = 0; break
                if cmd == "AT+VLS=1": ringing = False
                if cmd == "ATH": ringing, t_ring = True, time.monotonic() + 3.0
                send(b"\r\nOK\r\n")
        else:
            # in voice data the host sends audio (DLE-doubled 0x10) and ends with DLE ETX / DLE ! / DLE ^
            i = 0
            while i < len(buf):
                if buf[i] == 0x10 and i + 1 < len(buf):
                    code = buf[i + 1]
                    if code == 0x10: tx_bytes += 1; i += 2; continue
                    # as the real modem: a receive ends only with DLE ! and transmit/duplex only with DLE ETX
                    if (code == 0x21) == (mode == "VRX") and code in (0x21, 0x03):
                        leave(bytes([0x10, code])); buf = buf[i + 2:]; i = 0; break
                    i += 2; continue
                if buf[i] == 0x10: break                                   # a lone DLE: wait for its pair
                tx_bytes += 1; i += 1
            else:
                buf = b""
            if mode != "cmd" and i < len(buf) and buf[i:i + 1] == b"\x10": buf = buf[i:]
except KeyboardInterrupt:
    pass
