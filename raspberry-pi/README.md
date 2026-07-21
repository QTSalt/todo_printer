# raspberry-pi

Runs on the Pi. Pulls `UserPrintRequest` messages from a Pub/Sub
subscription on the `PrintRequest` topic and prints them on a USB ESC/POS
thermal receipt printer.

## 1. GCP setup (run these once, from your own machine)

The topic already exists (`PrintRequest`), but nothing is pulling from it
yet — a topic alone doesn't deliver anything, you need a subscription.

```powershell
gcloud pubsub subscriptions create print-request-sub --topic=PrintRequest
```

Create a dedicated service account for the Pi, scoped to just this
subscription (least privilege — it can't touch anything else in the
project):

```powershell
$PROJECT_ID = gcloud config get-value project
gcloud iam service-accounts create pi-printer-sub --display-name="Pi printer subscriber"
gcloud pubsub subscriptions add-iam-policy-binding print-request-sub --member="serviceAccount:pi-printer-sub@$PROJECT_ID.iam.gserviceaccount.com" --role="roles/pubsub.subscriber"
gcloud iam service-accounts keys create pi-printer-sub-key.json --iam-account="pi-printer-sub@$PROJECT_ID.iam.gserviceaccount.com"
```

That last command downloads a private key file to your current directory.
This is the one place in the whole project where a real GCP credential is
meant to sit on disk — the Pi is a physical device you control, not a
distributable app. Still, don't commit it (this repo's `.gitignore` already
excludes `raspberry-pi/*.json`).

Copy the key to the Pi (adjust the hostname/path to match your setup):

```powershell
scp pi-printer-sub-key.json pi@receipt-printer.local:/home/pi/todo-printer/raspberry-pi/pi-printer-sub-key.json
```

## 2. Get the code onto the Pi

Easiest is `git clone` this repo directly on the Pi, or `scp` the
`raspberry-pi/` folder over. Either way it should end up at
`/home/pi/todo-printer/raspberry-pi/` to match the paths in
`printer-subscriber.service` (edit that file if you put it somewhere else).

## 3. Python environment

SSH into the Pi:

```bash
cd /home/pi/todo-printer/raspberry-pi
python3 -m venv .venv
source .venv/bin/activate
pip install -r requirements.txt
```

ASCII art tickets are rendered to a bitmap and printed as an image — the
printer's own codepage can't display the Braille characters the art uses as
text (`?`), and even fonts that can draw Unicode may be missing those exact
glyphs (solid boxes instead of the art). `subscriber.py` decodes the
Braille dot bits itself and draws the bitmap directly, so no extra font
package is needed.

If you're on an 80mm printer instead of the default 58mm/32-column
assumption, set `PRINTER_IMAGE_WIDTH_PX=576` in `subscriber.env` (step 5)
so the art isn't rendered narrower than the paper.

## 4. Find your printer's USB IDs

Plug the printer into the Pi via USB, then:

```bash
lsusb
```

Find its line — something like `Bus 001 Device 004: ID 0416:5011 Winbond
Electronics Corp.` — the `ID vvvv:pppp` part is what you need
(`0416:5011` in that example; yours will differ).

## 5. Config

```bash
cp subscriber.env.example subscriber.env
nano subscriber.env
```

Fill in your real `GCP_PROJECT_ID`, confirm the `GOOGLE_APPLICATION_CREDENTIALS`
path matches where you copied the key file, and set
`PRINTER_USB_VENDOR_ID` / `PRINTER_USB_PRODUCT_ID` from the `lsusb` output.

## 6. USB permissions (so this can run without root)

```bash
sudo cp 99-thermal-printer.rules /etc/udev/rules.d/
sudo nano /etc/udev/rules.d/99-thermal-printer.rules   # fill in your real idVendor/idProduct
sudo udevadm control --reload-rules && sudo udevadm trigger
```

Unplug and replug the printer after this so the new rule applies.

## 7. Test it manually first

```bash
export $(cat subscriber.env | xargs)
python subscriber.py
```

Leave it running, then send a test print from your machine (the same curl
test from `cloud-function/printer-relay/README.md`, or the Android app).
You should see a log line and the printer should print. Ctrl+C to stop.

## 8. Run it as a service (auto-start on boot, auto-restart on crash)

```bash
sudo cp printer-subscriber.service /etc/systemd/system/
sudo nano /etc/systemd/system/printer-subscriber.service  # check the User/paths match your setup
sudo systemctl daemon-reload
sudo systemctl enable --now printer-subscriber
```

Check on it:

```bash
sudo systemctl status printer-subscriber
journalctl -u printer-subscriber -f
```
