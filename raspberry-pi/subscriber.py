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

ASCII art (TODO's asciiArt field, and ASCII-type tickets) is rendered to a
bitmap and sent via printer.image() rather than printer.text() -- see
render_art_image()/print_art(). This requires a monospace TTF with Braille
glyph coverage (DejaVu Sans Mono, installed via `fonts-dejavu-core`) since
the printer's own codepage can't display those characters as text.

See README.md in this directory for GCP subscription setup, USB
permissions, and running this as a systemd service.
"""
import json
import logging
import os
import sys

from escpos.printer import Usb
from google.cloud import pubsub_v1
from PIL import Image, ImageDraw, ImageFont

logging.basicConfig(level=logging.INFO, format="%(asctime)s %(levelname)s %(message)s")
log = logging.getLogger("printer-subscriber")

PROJECT_ID = os.environ.get("GCP_PROJECT_ID")
SUBSCRIPTION_ID = os.environ.get("PUBSUB_SUBSCRIPTION", "print-request-sub")

# Fill these in for your specific printer -- find them with `lsusb` once the
# printer is plugged in (look for the "ID vvvv:pppp" pair). See README.md.
USB_VENDOR_ID = int(os.environ.get("PRINTER_USB_VENDOR_ID", "0x0000"), 16)
USB_PRODUCT_ID = int(os.environ.get("PRINTER_USB_PRODUCT_ID", "0x0000"), 16)

# Art is rendered to a bitmap at this pixel width before printing (see
# render_art_image()). 384px matches the common 32-column / 58mm thermal
# printer; if you have an 80mm printer, bump this to 576 via the
# PRINTER_IMAGE_WIDTH_PX env var.
IMAGE_WIDTH_PX = int(os.environ.get("PRINTER_IMAGE_WIDTH_PX", "384"))

# Monospace TTF used to render art. DejaVu Sans Mono ships on Raspberry Pi OS
# (package fonts-dejavu-core) and, unlike the printer's own codepage, covers
# the Unicode Braille Pattern block (U+2800-U+28FF) used by the ASCII art.
ART_FONT_PATH = os.environ.get(
    "ASCII_ART_FONT_PATH", "/usr/share/fonts/truetype/dejavu/DejaVuSansMono.ttf"
)


def open_printer() -> Usb:
    return Usb(USB_VENDOR_ID, USB_PRODUCT_ID)


def render_art_image(art: str) -> Image.Image:
    """
    Renders multi-line text (typically the Braille-based ASCII art) to a
    1-bit bitmap sized to IMAGE_WIDTH_PX, shrinking the font as needed so
    the widest line fits. Most ESC/POS thermal printers only understand a
    single-byte codepage (e.g. CP437) when printing text, so Braille/Unicode
    characters come out as "?" -- printing a raster image instead sidesteps
    the codepage entirely.
    """
    lines = art.splitlines() or [""]
    font_size = 14
    font = ImageFont.truetype(ART_FONT_PATH, font_size)
    scratch = ImageDraw.Draw(Image.new("L", (1, 1)))

    def max_width() -> int:
        return max(scratch.textbbox((0, 0), line, font=font)[2] for line in lines)

    while max_width() > IMAGE_WIDTH_PX and font_size > 4:
        font_size -= 1
        font = ImageFont.truetype(ART_FONT_PATH, font_size)

    line_height = scratch.textbbox((0, 0), "Mg", font=font)[3] + 2
    img_width = max(max_width(), 1)
    img_height = line_height * len(lines) + 4

    img = Image.new("1", (IMAGE_WIDTH_PX, img_height), color=1)  # 1 = white bg
    draw = ImageDraw.Draw(img)
    x = max((IMAGE_WIDTH_PX - img_width) // 2, 0)
    y = 2
    for line in lines:
        draw.text((x, y), line, font=font, fill=0)  # 0 = black ink
        y += line_height
    return img


def print_art(printer: Usb, art: str) -> None:
    """Prints art as a centered bitmap; falls back to raw text (which may
    render as "?" for non-codepage characters) if image rendering fails."""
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
