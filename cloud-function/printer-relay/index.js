'use strict';

const { PubSub } = require('@google-cloud/pubsub');

const pubsub = new PubSub();
const topicName = process.env.PUBSUB_TOPIC;
const apiKey = process.env.API_KEY;

/**
 * HTTP Cloud Function that relays a serialized UserPrintRequest protobuf
 * message from the Android app to Pub/Sub.
 *
 * The Android app never holds GCP credentials; instead it POSTs the raw
 * serialized proto bytes here with a shared-secret header, and this
 * function (which runs with its own service account / IAM permissions)
 * publishes the message on the app's behalf.
 *
 * Request contract:
 *   POST /
 *   Header: X-Api-Key: <shared secret, matches API_KEY env var>
 *   Header: Content-Type: application/octet-stream
 *   Body:   raw bytes of the serialized UserPrintRequest message
 *
 * Response:
 *   200 { messageId: string }
 *   401 if the API key is missing/invalid
 *   400 if the body is empty
 *   500 on Pub/Sub publish failure
 */
exports.printerRelay = async (req, res) => {
  if (req.method !== 'POST') {
    res.status(405).send('Use POST');
    return;
  }

  if (!apiKey) {
    console.error('API_KEY env var is not set on the function.');
    res.status(500).send('Server misconfigured');
    return;
  }

  const providedKey = req.get('X-Api-Key');
  if (!providedKey || providedKey !== apiKey) {
    res.status(401).send('Unauthorized');
    return;
  }

  if (!topicName) {
    console.error('PUBSUB_TOPIC env var is not set on the function.');
    res.status(500).send('Server misconfigured');
    return;
  }

  // req.rawBody is the raw Buffer of the request body, provided by the
  // Cloud Functions / Cloud Run Functions runtime regardless of content type.
  const data = req.rawBody;
  if (!data || data.length === 0) {
    res.status(400).send('Empty request body');
    return;
  }

  try {
    const messageId = await pubsub.topic(topicName).publishMessage({ data });
    res.status(200).json({ messageId });
  } catch (err) {
    console.error('Failed to publish to Pub/Sub:', err);
    res.status(500).send('Failed to publish message');
  }
};
