# printer-relay

HTTP Cloud Function that sits between the Android app and Pub/Sub. It holds
the GCP credentials so the app never has to; the app POSTs a message body
with a shared-secret header, and this function publishes it to your topic
as-is (it doesn't inspect or transform the body at all).

**Important:** if your Pub/Sub topic has a schema attached (check with
`gcloud pubsub topics list` — look for a `schemaSettings` block), Pub/Sub
validates whatever gets published against it. An `encoding: JSON` schema
means the POST body needs to be JSON text matching that schema's field
names, not raw serialized protobuf bytes. Send raw binary and the publish
will fail with a `NOT_FOUND`/schema-mismatch style error from the Pub/Sub
client, visible in `gcloud functions logs read`.

## Deploy

Requires a GCP project with billing enabled and the Cloud Functions,
Cloud Build, and Pub/Sub APIs turned on.

Run this from inside `cloud-function/printer-relay/` (the directory
containing `index.js` and `package.json` — `--source=.` deploys whatever's
in your current directory).

**Recommended: use an env vars file.** Passing `PUBSUB_TOPIC=...,API_KEY=...`
inline on the command line is easy to mangle (the comma between the two
pairs is an easy thing to lose when copy-pasting into a terminal, and it
fails silently — gcloud just merges them into one variable instead of
erroring). Avoid that entirely:

```powershell
Copy-Item env-vars.example.yaml env-vars.yaml
notepad env-vars.yaml   # fill in your real topic name and secret, save
gcloud functions deploy printerRelay --gen2 --runtime=nodejs22 --region=us-central1 --source=. --entry-point=printerRelay --trigger-http --allow-unauthenticated --env-vars-file=env-vars.yaml
```

`env-vars.yaml` is gitignored, so the real secret never gets committed.

Alternatively, the inline flag still works if you prefer it — just double
and triple check there's a literal comma (not a space) between the two
`KEY=VALUE` pairs:

macOS/Linux/bash:

```bash
gcloud functions deploy printerRelay \
  --gen2 \
  --runtime=nodejs22 \
  --region=us-central1 \
  --source=. \
  --entry-point=printerRelay \
  --trigger-http \
  --allow-unauthenticated \
  --set-env-vars=PUBSUB_TOPIC=YOUR_TOPIC_NAME,API_KEY=YOUR_SHARED_SECRET
```

Windows PowerShell (no `\` line continuation, so it's one line):

```powershell
gcloud functions deploy printerRelay --gen2 --runtime=nodejs22 --region=us-central1 --source=. --entry-point=printerRelay --trigger-http --allow-unauthenticated --set-env-vars=PUBSUB_TOPIC=YOUR_TOPIC_NAME,API_KEY=YOUR_SHARED_SECRET
```

Replace `YOUR_TOPIC_NAME` with your existing Pub/Sub topic ID, and
`YOUR_SHARED_SECRET` with a long random string (e.g. `openssl rand -hex 32`,
or `[guid]::NewGuid()` in PowerShell). That same secret goes into the
Android app's config (see the app's `local.properties`, not committed to
git).

The function's runtime service account needs the `roles/pubsub.publisher`
role on that topic. For Gen 2 functions this is the default Compute Engine
service account (the same one used for the Cloud Build fix above), not the
App Engine one:

```powershell
$PROJECT_ID = gcloud config get-value project
$PROJECT_NUMBER = gcloud projects describe $PROJECT_ID --format='value(projectNumber)'
gcloud pubsub topics add-iam-policy-binding YOUR_TOPIC_NAME --member="serviceAccount:$PROJECT_NUMBER-compute@developer.gserviceaccount.com" --role="roles/pubsub.publisher"
```

(If you've set a custom runtime service account via `--run-service-account`,
grant the role to that one instead — check the deploy output or Cloud
Console for the exact identity.)

If a publish still fails after this, check the function's own logs for the
underlying Pub/Sub error:

```powershell
gcloud functions logs read printerRelay --gen2 --region=us-central1 --limit=20
```

`--allow-unauthenticated` is fine here because the shared secret in the
`X-Api-Key` header is the actual gate; anyone without it gets a 401 before
anything touches Pub/Sub. For extra hardening later, consider swapping the
static API key for Secret Manager + Firebase Auth, but this is enough for a
personal, low-traffic app.

### Troubleshooting: "missing permission on the build service account"

If deploy fails with `Could not build the function due to a missing
permission on the build service account`, it's because newer GCP projects
don't automatically grant Cloud Build's default service account the role it
needs (a platform-wide default change, not something specific to this repo).
Fix:

```powershell
$PROJECT_ID = gcloud config get-value project
$PROJECT_NUMBER = gcloud projects describe $PROJECT_ID --format='value(projectNumber)'
gcloud projects add-iam-policy-binding $PROJECT_ID --member="serviceAccount:$PROJECT_NUMBER-compute@developer.gserviceaccount.com" --role="roles/cloudbuild.builds.builder"
```

Then rerun `gcloud functions deploy`. See [Google's build troubleshooting
docs](https://docs.cloud.google.com/functions/docs/troubleshooting#build-service-account)
for the other variants of this error.

## Local test after deploy

If your topic has a JSON-encoding schema (see above), test with a JSON body
that matches it — proto3 JSON uses lowerCamelCase field names and the enum's
string name. `test-payload.json` in this folder is a ready-made example;
using `--data-binary @file` instead of an inline string sidesteps all the
shell-quoting headaches:

```powershell
$url = gcloud functions describe printerRelay --gen2 --region=us-central1 --format='value(serviceConfig.uri)'
curl.exe -X POST $url -H "X-Api-Key: YOUR_SHARED_SECRET" -H "Content-Type: application/json" --data-binary "@test-payload.json"
```

A success returns `{"messageId":"..."}`.
