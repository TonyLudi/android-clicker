#!/usr/bin/env python3
"""macOS spoken countdown for a manual tap; no phone control or clicking.

python3 countdown.py                 # next 06:59:59.650, Hong Kong time
python3 countdown.py --test          # audible rehearsal, 15 seconds from ready
python3 countdown.py --test --measure # press SPACE at beep onset; save timestamp
python3 countdown.py --time 18:59:59.500 --date 2026-09-15

Without --date, select today if the target time is still ahead; at or after
that time, select tomorrow. Each run alerts once and exits. Start at least
20 seconds ahead to allow audio preparation and the full 10-second countdown.
"""

import argparse
import csv
import math
from contextlib import contextmanager
import os
import select
from array import array
from datetime import datetime, time as wall_time, timedelta
from pathlib import Path
import shutil
import subprocess
import sys
import tempfile
import termios
import time
import tty
import wave
from zoneinfo import ZoneInfo, ZoneInfoNotFoundError


RATE = 44100
WORDS = "10 9 8 7 6 5 4 3 2 1".split()


def make_beep():
    """50 ms, 1500 Hz tone; short edge ramps avoid a harsh waveform click."""
    count = round(RATE * 0.050)
    attack = round(RATE * 0.001)
    release = round(RATE * 0.005)
    return array("h", (
        round(14000 * min(1, i / attack, (count - 1 - i) / release)
              * math.sin(2 * math.pi * 1500 * i / RATE))
        for i in range(count)
    ))


def make_audio(folder, voice):
    """Render a single track, with cue onsets exactly one second apart."""
    clips = []
    for word in WORDS:
        path = folder / (word + ".wav")
        subprocess.run(
            ["say", "-v", voice, "-r", "240", "-o", str(path),
             "--file-format=WAVE", "--data-format=LEI16@44100", word],
            check=True, capture_output=True,
        )
        with wave.open(str(path), "rb") as source:
            if (source.getnchannels(), source.getsampwidth(), source.getframerate()) != (1, 2, RATE):
                raise ValueError("Unexpected speech audio format")
            samples = array("h", source.readframes(source.getnframes()))
        if sys.byteorder != "little":
            samples.byteswap()
        # Remove synthesizer padding so each spoken cue begins at its slot.
        active = [i for i, value in enumerate(samples) if abs(value) > 100]
        if not active:
            raise ValueError("Speech synthesis produced an empty cue")
        samples = samples[active[0]:active[-1] + 1]
        if len(samples) >= RATE:
            raise ValueError("Voice speaks too slowly for one-second cues")
        clips.append(samples)
    clips.append(make_beep())
    track = array("h", [0]) * (10 * RATE + len(clips[-1]) + RATE // 2)
    for index, clip in enumerate(clips):
        start = index * RATE
        track[start:start + len(clip)] = clip
    if sys.byteorder != "little":
        track.byteswap()
    output = folder / "countdown.wav"
    with wave.open(str(output), "wb") as destination:
        destination.setnchannels(1)
        destination.setsampwidth(2)
        destination.setframerate(RATE)
        destination.writeframes(track.tobytes())
    return output


def choose_target(args, now):
    if args.test:
        return now + timedelta(seconds=15)
    at = wall_time.fromisoformat(args.time)
    if at.tzinfo is not None:
        raise ValueError("Use --timezone for the timezone; --time must be a local clock time")
    day = datetime.strptime(args.date, "%Y-%m-%d").date() if args.date else now.date()
    target = datetime.combine(day, at, tzinfo=now.tzinfo)
    if not args.date and target <= now:
        target = datetime.combine(day + timedelta(days=1), at, tzinfo=now.tzinfo)
    return target


def wait_until(timestamp):
    # Recheck the wall clock while waiting, so clock corrections are respected.
    while True:
        remaining = timestamp - time.time()
        if remaining <= 0:
            return
        time.sleep(min(0.25, max(0.001, remaining / 2)))


@contextmanager
def immediate_keyboard(fd):
    """Read without Enter, retaining Ctrl-C and restoring terminal on exit."""
    previous = termios.tcgetattr(fd)
    try:
        tty.setcbreak(fd)
        termios.tcflush(fd, termios.TCIFLUSH)
        yield
    finally:
        termios.tcsetattr(fd, termios.TCSADRAIN, previous)


def capture_space(fd, timeout):
    """Timestamp receipt by this process, not the physical key switch event."""
    deadline = time.monotonic() + timeout
    while True:
        remaining = deadline - time.monotonic()
        if remaining <= 0:
            return None
        ready, _, _ = select.select([fd], [], [], remaining)
        if ready:
            key = os.read(fd, 1)
            received_ns = time.time_ns()
            if not key:
                raise RuntimeError("Terminal input closed during measurement")
            if key == b" ":
                return received_ns


def save_measurement(path, target, received_ns, launch_ns, latency_ms):
    received = datetime.fromtimestamp(received_ns / 1e9, target.tzinfo)
    offset_ms = (received_ns - round(target.timestamp() * 1e9)) / 1e6
    path = Path(path).expanduser().resolve()
    exists = path.exists() and path.stat().st_size > 0
    with path.open("a", newline="") as output:
        writer = csv.writer(output)
        if not exists:
            writer.writerow(["scheduled_go", "key_received", "key_received_unix_ns",
                             "offset_from_scheduled_go_ms", "audio_launch_unix_ns",
                             "configured_audio_latency_ms"])
        writer.writerow([target.isoformat(timespec="milliseconds"),
                         received.isoformat(timespec="microseconds"), received_ns,
                         f"{offset_ms:.3f}", launch_ns, latency_ms])
    print("\nSPACE received: " + received.isoformat(timespec="milliseconds"), flush=True)
    print(f"Offset from scheduled beep onset: {offset_ms:+.1f} ms "
          "(negative = early, positive = late)", flush=True)
    print("Saved: " + str(path), flush=True)
    return offset_ms


def main():
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    parser.add_argument("--time", default="06:59:59.650", help="Beep onset in 24-hour HH:MM:SS.sss format (default: 06:59:59.650)")
    parser.add_argument("--date", help="Optional exact date, YYYY-MM-DD; otherwise next occurrence")
    parser.add_argument("--timezone", default="Asia/Hong_Kong")
    parser.add_argument("--voice", default="Samantha", help="Installed macOS voice")
    parser.add_argument("--test", action="store_true", help="Rehearse 15 seconds after audio preparation")
    parser.add_argument("--measure", action="store_true", help="Capture the first SPACE during/after countdown, without Enter")
    parser.add_argument("--log", default=str(Path(__file__).resolve().with_name("reaction_times.csv")),
                        help="CSV file to append measurements to")
    parser.add_argument("--audio-latency-ms", type=float, default=0,
                        help="Measured audio startup delay to compensate for (default: 0)")
    args = parser.parse_args()
    if not 0 <= args.audio_latency_ms <= 5000:
        parser.error("--audio-latency-ms must be between 0 and 5000")
    if args.measure and not sys.stdin.isatty():
        parser.error("--measure needs an interactive terminal. Run this command in Terminal.")
    for executable in ("say", "afplay", "caffeinate"):
        if not shutil.which(executable):
            parser.error("This script requires macOS command: " + executable)
    keeper = player = None
    try:
        zone = ZoneInfo(args.timezone)
        # Resolve the intended date before preparation; never silently skip a
        # target that passes while speech is being rendered.
        target = None if args.test else choose_target(args, datetime.now(zone))
        keeper = subprocess.Popen(["caffeinate", "-i"])
        with tempfile.TemporaryDirectory(prefix="manual-tap-countdown-") as folder:
            print("Preparing spoken cues (no sound yet)...", flush=True)
            audio = make_audio(Path(folder), args.voice)
            if args.test:
                target = choose_target(args, datetime.now(zone))
            start = target.timestamp() - 10 - args.audio_latency_ms / 1000
            if start <= time.time():
                raise ValueError("Too late for the full countdown. Choose a later time or use --test.")
            print("Beep onset target: " + target.isoformat(timespec="milliseconds"), flush=True)
            print("Audio: 10, 9, ... 1, BEEP. Tap at the START of the beep. Ctrl-C cancels.", flush=True)
            print("Use built-in/wired audio; keep the Mac powered and its clock synchronized.", flush=True)
            print("Audio output and human reaction add delay; exact tap timing is not guaranteed.", flush=True)
            if args.measure:
                print("MEASUREMENT: focus this terminal and press SPACE once at beep onset.", flush=True)
                print("Captures from countdown start, including early presses; times out 10 seconds after beep onset.", flush=True)
                print("Result includes audio/keyboard/OS delay, not just human reaction time.", flush=True)
            wait_until(start)
            if time.time() - start > 0.1:
                raise ValueError("Missed the audio start by over 100 ms; countdown cancelled.")
            if args.measure:
                with immediate_keyboard(sys.stdin.fileno()):
                    launch_ns = time.time_ns()
                    player = subprocess.Popen(["afplay", str(audio)])
                    received_ns = capture_space(sys.stdin.fileno(), max(0, target.timestamp() + 10 - time.time()))
                if received_ns is None:
                    print("No SPACE received; no measurement saved.", flush=True)
                else:
                    save_measurement(args.log, target, received_ns, launch_ns, args.audio_latency_ms)
            else:
                player = subprocess.Popen(["afplay", str(audio)])
            code = player.wait()
            if code:
                raise RuntimeError("Audio playback failed (exit code %s)" % code)
            print("Countdown finished.")
        return 0
    except KeyboardInterrupt:
        print("\nCancelled.")
        return 130
    except (ValueError, RuntimeError, OSError, ZoneInfoNotFoundError, subprocess.CalledProcessError) as error:
        print("Error: " + str(error), file=sys.stderr)
        if isinstance(error, subprocess.CalledProcessError) and error.stderr:
            print(error.stderr.decode(errors="replace"), file=sys.stderr)
        return 1
    finally:
        for process in (player, keeper):
            if process is not None and process.poll() is None:
                process.terminate()
                process.wait()


if __name__ == "__main__":
    sys.exit(main())
