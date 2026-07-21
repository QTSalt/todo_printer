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

ASCII art (TODO's asciiArt field, and ASCII-type tickets) is Unicode
Braille-pattern-block text, decoded bit-by-bit into a 1-bit bitmap and sent
via printer.image() rather than printer.text() -- see
render_art_image()/print_art(). This is done by hand rather than via a font
because the printer's own codepage can't display Braille characters as text
at all, and fonts that lack Braille glyphs render them as solid placeholder
boxes instead of failing loudly.

See README.md in this directory for GCP subscription setup, USB
permissions, and running this as a systemd service.
"""
import json
import logging
import os
import sys

from escpos.printer import Usb
from google.cloud import pubsub_v1
from PIL import Image, ImageDraw

logging.basicConfig(level=logging.INFO, format="%(asctime)s %(levelname)s %(message)s")
log = logging.getLogger("printer-subscriber")

PROJECT_ID = os.environ.get("GCP_PROJECT_ID")
SUBSCRIPTION_ID = os.environ.get("PUBSUB_SUBSCRIPTION", "print-request-sub")

# Fill these in for your specific printer -- find them with `lsusb` once the
# printer is plugged in (look for the "ID vvvv:pppp" pair). See README.md.
USB_VENDOR_ID = int(os.environ.get("PRINTER_USB_VENDOR_ID", "0x0000"), 16)
USB_PRODUCT_ID = int(os.environ.get("PRINTER_USB_PRODUCT_ID", "0x0000"), 16)

# Art is rendered to a bitmap at up to this pixel width before printing (see
# render_art_image()). 384px matches the common 32-column / 58mm thermal
# printer; if you have an 80mm printer, bump this to 576 via the
# PRINTER_IMAGE_WIDTH_PX env var.
IMAGE_WIDTH_PX = int(os.environ.get("PRINTER_IMAGE_WIDTH_PX", "384"))

# Each Braille Pattern character (U+2800-U+28FF) encodes a 2-wide x 4-tall
# grid of binary "pixels" in its low 8 bits -- this list maps bit index to
# (row, col) within that grid, per the Unicode Braille dot numbering.
BRAILLE_BASE = 0x2800
BRAILLE_DOT_POSITIONS = [(0, 0), (1, 0), (2, 0), (0, 1), (1, 1), (2, 1), (3, 0), (3, 1)]


def open_printer() -> Usb:
    return Usb(USB_VENDOR_ID, USB_PRODUCT_ID)


def render_art_image(art: str) -> Image.Image:
    """
    Renders Braille-pattern-block "ASCII art" to a 1-bit bitmap by decoding
    each character's dot bits directly (see BRAILLE_DOT_POSITIONS) rather
    than drawing it as text with a font.

    This matters for two reasons: most ESC/POS thermal printers only
    understand a single-byte codepage (e.g. CP437) in text mode, so Braille
    characters print as "?" there -- and even a font capable of *drawing*
    Unicode text may not have glyphs for this specific block, in which case
    it silently substitutes its ".notdef" placeholder, which is why this
    printed as solid rectangles instead of the art. Decoding the dot bits
    ourselves sidesteps both: no codepage, no font, no missing glyphs.
    """
    lines = art.splitlines() or [""]
    max_cols = max((len(line) for line in lines), default=1) or 1

    # Each character is 2 dot-columns wide; size dots so the widest line
    # fills IMAGE_WIDTH_PX without exceeding it.
    dot_px = max(1, IMAGE_WIDTH_PX // (max_cols * 2))
    cell_w, cell_h = dot_px * 2, dot_px * 4
    art_width = max_cols * cell_w
    img_height = max(len(lines) * cell_h, 1)

    img = Image.new("1", (IMAGE_WIDTH_PX, img_height), color=1)  # 1 = white bg
    draw = ImageDraw.Draw(img)
    x_offset = max((IMAGE_WIDTH_PX - art_width) // 2, 0)

    for row_index, line in enumerate(lines):
        y0 = row_index * cell_h
        for col_index, ch in enumerate(line):
            code = ord(ch) - BRAILLE_BASE
            if not (0 <= code <= 0xFF):
                continue  # not a Braille pattern char (e.g. stray whitespace)
            x0 = x_offset + col_index * cell_w
            for bit, (dr, dc) in enumerate(BRAILLE_DOT_POSITIONS):
                if code & (1 << bit):
                    x, y = x0 + dc * dot_px, y0 + dr * dot_px
                    draw.rectangle([x, y, x + dot_px - 1, y + dot_px - 1], fill=0)

    return img


def print_art(printer: Usb, art: str) -> None:
    """Prints art as a centered bitmap; falls back to raw text (which may
    render as "?" or blank for non-codepage characters) if image rendering
    or printing fails for some other reason (e.g. a hardware/driver issue)."""
    try:
        img = render_art_image(art)
        printer.set(align="center")
        printer.image(img)
        printer.set(align="left")
    except Exception:
        log.exception("Failed to render art as an image, falling back to raw text")
        printer.set(align="center", bold=False, width=1, height=1)
        printer.text(f"{art}\n")
        printer.set(align="left", bold=False, width=1, height=1)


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
            print_art(printer, ascii_art)
    elif ticket_type == "GROCERY_LIST":
        for item in items:
            printer.text(f"- {item}\n")
    elif ticket_type == "MENU":
        for item in items:
            printer.text(f"* {item}\n")
    elif ticket_type == "ASCII":
        for item in items:
            print_art(printer, item)
    else:  # unrecognized type: print lines as-is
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
