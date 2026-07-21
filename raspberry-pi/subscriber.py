#!/usr/bin/env python3
"""
Pulls UserPrintRequest messages from the PrintRequest Pub/Sub subscription
and prints them on a USB ESC/POS thermal receipt printer.

Message body is JSON (the topic has a JSON-encoding schema attached),
shaped like:

{
  "userName": "quinn",
  "ticketType": "TODO",          # TODO | MENU | GROCERY_LIST | ASCII
  "header": "Today's TODOs",
  "listItems": ["Buy milk", "Walk the dog"]
}

For TODO tickets specifically, the Android app sends one message per item
(one physical ticket each), with listItems positionally encoding
[quote, item, asciiArt] -- see print_ticket() below.

See README.md in this directory for GCP subscription setup, USB
permissions, and running this as a systemd service.
"""
import json
import logging
import os
import sys

from escpos.printer import Usb
from google.cloud import pubsub_v1

logging.basicConfig(level=logging.INFO, format="%(asctime)s %(levelname)s %(message)s")
log = logging.getLogger("printer-subscriber")

PROJECT_ID = os.environ.get("GCP_PROJECT_ID")
SUBSCRIPTION_ID = os.environ.get("PUBSUB_SUBSCRIPTION", "print-request-sub")

# Fill these in for your specific printer -- find them with `lsusb` once the
# printer is plugged in (look for the "ID vvvv:pppp" pair). See README.md.
USB_VENDOR_ID = int(os.environ.get("PRINTER_USB_VENDOR_ID", "0x0000"), 16)
USB_PRODUCT_ID = int(os.environ.get("PRINTER_USB_PRODUCT_ID", "0x0000"), 16)


def open_printer() -> Usb:
    return Usb(USB_VENDOR_ID, USB_PRODUCT_ID)


def print_ticket(printer: Usb, payload: dict) -> None:
    user_name = payload.get("userName", "")
    ticket_type = payload.get("ticketType", "TODO")
    header = payload.get("header", "")
    items = payload.get("listItems", [])

    printer.set(align="center", bold=True, width=2, height=2)
    printer.text(f"{header}\n")
    printer.set(align="center", bold=False, width=1, height=1)
    if user_name:
        printer.text(f"for {user_name}\n")
    printer.text("-" * 32 + "\n")

    printer.set(align="left", bold=False, width=1, height=1)
    if ticket_type == "TODO":
        # Each TODO ticket is one item, sent as its own message. Convention
        # (see the Android app's buildTodoTicketRequest): listItems is
        # [quote, item, asciiArt], with quote/asciiArt optional so this
        # still degrades gracefully for older/simpler callers.
        quote = items[0] if len(items) > 0 else None
        item_text = items[1] if len(items) > 1 else (items[0] if len(items) == 1 else None)
        ascii_art = items[2] if len(items) > 2 else None

        if quote:
            printer.set(align="center", bold=False, width=1, height=1)
            printer.text(f"{quote}\n")
            printer.text("-" * 32 + "\n")
            printer.set(align="left", bold=False, width=1, height=1)

        if item_text:
            printer.text(f"[ ] {item_text}\n")

        if ascii_art:
            printer.text("\n")
            printer.set(align="center", bold=False, width=1, height=1)
            # NOTE: this art uses Unicode Braille Pattern characters. Most
            # ESC/POS thermal printers only understand a single-byte
            # codepage (e.g. CP437), not arbitrary Unicode -- if this prints
            # as garbled characters instead of the art, it needs to be
            # rendered to a bitmap (e.g. with Pillow) and sent via
            # printer.image(...) instead of printer.text(...).
            printer.text(f"{ascii_art}\n")
            printer.set(align="left", bold=False, width=1, height=1)
    elif ticket_type == "GROCERY_LIST":
        for item in items:
            printer.text(f"- {item}\n")
    elif ticket_type == "MENU":
        for item in items:
            printer.text(f"* {item}\n")
    else:  # ASCII or anything else: print lines as-is
        for item in items:
            printer.text(f"{item}\n")

    printer.text("\n")
    printer.cut()


def handle_message(message) -> None:
    try:
        payload = json.loads(message.data.decode("utf-8"))
        log.info("Printing ticket for %s: %s", payload.get("userName"), payload.get("header"))
        printer = open_printer()
        try:
            print_ticket(printer, payload)
        finally:
            printer.close()
        message.ack()
    except Exception:
        log.exception("Failed to print message %s, nacking for retry", message.message_id)
        message.nack()


def main() -> None:
    if not PROJECT_ID:
        log.error("Set GCP_PROJECT_ID (see README.md)")
        sys.exit(1)

    subscriber = pubsub_v1.SubscriberClient()
    subscription_path = subscriber.subscription_path(PROJECT_ID, SUBSCRIPTION_ID)

    log.info("Listening on %s", subscription_path)
    future = subscriber.subscribe(subscription_path, callback=handle_message)

    with subscriber:
        try:
            future.result()
        except KeyboardInterrupt:
            future.cancel()
            future.result()


if __name__ == "__main__":
    main()
