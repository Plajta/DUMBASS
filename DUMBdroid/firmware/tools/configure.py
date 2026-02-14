#!/usr/bin/env python3
"""
ESP32 Mesh Node Configurator
─────────────────────────────
Sends commands to the ESP32 over USB serial:
  - Syncs current time
  - Sets the broadcast alert message
  - Sets urgency level

Usage:
  python configure.py                           # Just sync time
  python configure.py --msg "Emergency text"    # Sync time + set message
  python configure.py --port /dev/ttyACM1       # Use different port
  python configure.py --urgency 10              # Set urgency (0=normal, 10+=critical)
  python configure.py --interactive             # Interactive mode
"""

import argparse
import sys
import time

try:
    import serial
except ImportError:
    print("ERROR: pyserial not installed. Run: pip install pyserial")
    sys.exit(1)


def send_cmd(ser, cmd):
    """Send a command and wait for response."""
    ser.write((cmd + "\n").encode())
    time.sleep(0.3)
    # Read any response
    while ser.in_waiting:
        line = ser.readline().decode(errors="replace").strip()
        if line:
            print(f"  ESP32> {line}")


def sync_time(ser):
    """Send current epoch milliseconds to the ESP32."""
    epoch_ms = int(time.time() * 1000)
    print(f"⏰ Syncing time: {epoch_ms} ({time.strftime('%Y-%m-%d %H:%M:%S')})")
    send_cmd(ser, f"TIME {epoch_ms}")


def set_message(ser, msg):
    """Set the broadcast message."""
    print(f"📝 Setting message: {msg[:60]}...")
    send_cmd(ser, f"MSG {msg}")


def set_urgency(ser, urg):
    """Set urgency level."""
    print(f"🔴 Setting urgency: {urg}")
    send_cmd(ser, f"URG {urg}")


def get_status(ser):
    """Get device status."""
    print("📊 Requesting status...")
    send_cmd(ser, "STATUS")


def interactive_mode(ser):
    """Interactive command mode."""
    print("\n🔌 Interactive mode. Type commands (TIME/MSG/URG/STATUS) or 'quit'.")
    print("   Example: MSG Hello World!")
    print("   Example: TIME (auto-syncs current time)")
    print()
    while True:
        try:
            cmd = input("ESP32> ").strip()
        except (EOFError, KeyboardInterrupt):
            break
        if not cmd:
            continue
        if cmd.lower() in ("quit", "exit", "q"):
            break
        if cmd.upper() == "TIME":
            sync_time(ser)
        else:
            send_cmd(ser, cmd)
    print("Bye!")


def main():
    parser = argparse.ArgumentParser(description="ESP32 Mesh Node Configurator")
    parser.add_argument("--port", "-p", default="/dev/ttyACM0",
                        help="Serial port (default: /dev/ttyACM0)")
    parser.add_argument("--baud", "-b", type=int, default=115200,
                        help="Baud rate (default: 115200)")
    parser.add_argument("--msg", "-m", type=str,
                        help="Set the broadcast alert message")
    parser.add_argument("--urgency", "-u", type=int,
                        help="Set urgency level (0=normal, 10+=critical/red)")
    parser.add_argument("--interactive", "-i", action="store_true",
                        help="Enter interactive command mode")
    parser.add_argument("--no-time", action="store_true",
                        help="Skip time sync")
    args = parser.parse_args()

    print(f"🔌 Connecting to {args.port} at {args.baud} baud...")
    try:
        ser = serial.Serial(args.port, args.baud, timeout=2)
    except serial.SerialException as e:
        print(f"ERROR: {e}")
        sys.exit(1)

    time.sleep(0.5)  # Wait for connection to stabilize
    # Flush any pending output
    ser.reset_input_buffer()

    try:
        # Always sync time first (unless --no-time)
        if not args.no_time:
            sync_time(ser)

        if args.msg:
            set_message(ser, args.msg)

        if args.urgency is not None:
            set_urgency(ser, args.urgency)

        if args.interactive:
            interactive_mode(ser)
        elif not args.msg and not args.urgency and args.no_time:
            get_status(ser)

    finally:
        ser.close()
        print("✅ Done.")


if __name__ == "__main__":
    main()
