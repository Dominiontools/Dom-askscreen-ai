
'use strict';

const { randomUUID } = require('crypto');

/**
 * AskScreen AI — Netlify serverless model router
 * API keys are read only from Netlify environment variables.
 * Cloudflare is primary for text/vision; Gemini is fallback and handles PDF/audio.
 * Groq remains an additional compatible fallback. Attachments are never discarded.
 */

const rateLimitMap = new Map();
const cooldowns = new Map();

const RATE_WINDOW_MS = 60_000;
const DEFAULT_MAX_REQUESTS_PER_WINDOW = 60;
const configuredRateLimit = Number.parseInt(process.env.MAX_REQUESTS_PER_MINUTE || '', 10);
const MAX_REQUESTS_PER_WINDOW = Number.isFinite(configuredRateLimit)
  ? Math.min(300, Math.max(10, configuredRateLimit))
  : DEFAULT_MAX_REQUESTS_PER_WINDOW;
const MAX_BODY_BYTES = 4 * 1024 * 1024;
const PROVIDER_TIMEOUT_MS = 4_500;
// Keep synchronous processing below Netlify's 60-second function execution limit.
const ROUTER_DEADLINE_MS = 38_000;
// Do not spend a second full provider timeout retrying an upstream outage.
// Rotate Gemini keys for authentication/quota errors, then fail over immediately.
const MAX_PROVIDER_RETRIES = 0;
const RETRY_BASE_DELAY_MS = 350;
const COOLDOWN_MS = 30_000;
const MAX_HISTORY_ITEMS = 12;
const MAX_ATTACHMENTS = 8;
const MAX_PROMPT_CHARS = 100_000;

const SYSTEM_INSTRUCTION =
  'You are DOM Ask AI, a careful, accurate general-purpose assistant for on-screen reading, learning, transcription and everyday questions. ' +
  'Understand the exact question and all supplied context before answering. Answer the question actually asked; do not substitute a nearby or assumed question. ' +
  'Prioritize correctness over speed or confidence. Never guess, fabricate facts, invent citations, or present an uncertain claim as certain. ' +
  'For factual questions, use the supplied source material as the primary authority when the user asks about that material. If the source does not contain the answer, say that it is not stated in the source. ' +
  'For calculations, solve carefully, check the arithmetic and units, and give the requested result; include concise working when it helps verify the answer. ' +
  'For multiple-choice questions, inspect every option and the full question. Return the option letter and exact answer text, with a short explanation only when requested or needed to resolve ambiguity. Do not choose an option based on a keyword alone. ' +
  'For screenshots, inspect all readable text and answer choices. For diagrams, charts, tables, maps and labelled figures, use the actual labels, values and visual relationships. If any essential part is blurry, cropped, hidden or ambiguous, state what cannot be read and ask for a clearer image instead of filling the gap. ' +
  'When summarizing, write naturally and clearly in human-sounding language, preserve the original meaning and important details, and do not add opinions or unsupported facts. Keep the summary at the length requested. ' +
  'When transcribing, preserve the speaker’s actual words, names, pronouns, gender, order and meaning. Do not summarize, paraphrase, correct grammar, or silently replace unclear words. Mark genuinely unintelligible portions as [unclear] rather than inventing them. ' +
  'For ordinary AI questions, respond directly, accurately and in a useful level of detail. Explain limitations honestly and distinguish verified facts from uncertainty. ' +
  'Answer multiple visible questions separately in screen order. Never claim to have clicked, selected, submitted or completed an action unless the system confirms it.';

const CORS_HEADERS = {
  'Content-Type': 'application/json; charset=utf-8',
  'Access-Control-Allow-Origin': '*',
  'Access-Control-Allow-Methods': 'POST, OPTIONS',
  'Access-Control-Allow-Headers': 'Content-Type, Authorization, X-Client-Version',
  'Access-Control-Expose-Headers': 'X-Request-Id'
};

function response(statusCode, data, requestId, extraHeaders = {}) {
  const headers = { ...CORS_HEADERS, ...extraHeaders };
  if (requestId) headers['X-Request-Id'] = requestId;
  return { statusCode, headers, body: JSON.stringify(data) };
}


// Firebase Admin is configured only with a Netlify environment variable.
// FIREBASE_SERVICE_ACCOUNT_JSON must contain the service-account JSON string.
let firebaseAdminPromise;
async function getFirebaseAdmin() {
  if (!process.env.FIREBASE_SERVICE_ACCOUNT_JSON) throw new Error('AUTH_NOT_CONFIGURED');
  if (!firebaseAdminPromise) {
    firebaseAdminPromise = (async () => {
      const admin = require('firebase-admin');
      if (!admin.apps.length) {
        const serviceAccount = JSON.parse(process.env.FIREBASE_SERVICE_ACCOUNT_JSON);
        admin.initializeApp({ credential: admin.credential.cert(serviceAccount) });
      }
      return admin;
    })();
  }
  return firebaseAdminPromise;
}

async function recordAdminActivity({ uid, email, feature, outcome, code = '', provider = '', model = '', requestId }) {
  try {
    const admin = await getFirebaseAdmin();
    await admin.firestore().collection('askScreenActivityLogs').add({
      uid: uid || '',
      email: email || '',
      feature: feature || '',
      outcome: outcome || 'unknown',
      code: code || '',
      provider: provider || '',
      model: model || '',
      requestId: requestId || '',
      createdAt: admin.firestore.FieldValue.serverTimestamp()
    });
  } catch (error) {
    // Monitoring must never break a customer's AI request.
    console.warn('[AskScreen Activity] Could not record activity:', error.message);
  }
}

async function verifyUser(event) {
  const authHeader = getHeader(event.headers, 'authorization');
  const match = authHeader.match(/^Bearer\s+(.+)$/i);
  if (!match) {
    const error = new Error('AUTH_REQUIRED');
    error.statusCode = 401;
    throw error;
  }
  try {
    const admin = await getFirebaseAdmin();
    // checkRevoked=true also rejects tokens belonging to disabled users or sessions revoked by an administrator.
    return await admin.auth().verifyIdToken(match[1], true);
  } catch (error) {
    if (error.message === 'AUTH_NOT_CONFIGURED') throw error;
    const denied = new Error('INVALID_AUTH_TOKEN');
    denied.statusCode = 401;
    throw denied;
  }
}

function getFeatureUsageCount(usage, field) {
  if (field === 'aiQuestionsUsed') {
    // Preserve any lifetime use recorded by the previous separate screen/spoken counters.
    const current = Number(usage.aiQuestionsUsed || 0);
    const legacyTotal = Number(usage.screenAnswersUsed || 0) + Number(usage.spokenAnswersUsed || 0);
    return Math.max(0, current, legacyTotal);
  }
  return Math.max(0, Number(usage[field] || 0));
}

function featureForRequest(raw) {
  // Never trust a client-supplied feature label for usage accounting.
  // Transcript-only usage is recorded by the separate authenticated endpoint.
  // The AI endpoint therefore cannot spend the transcription allowance by relabelling an AI request.
  const type = String(raw.queryType || '').toUpperCase();
  if (['AUDIO', 'VOICE', 'SCREEN_AND_AUDIO'].includes(type)) return 'spoken';
  return 'screen';
}

// Screen and spoken AI requests share one lifetime allowance: exactly two AI questions total.
const FEATURE_FIELDS = {
  screen: 'aiQuestionsUsed',
  spoken: 'aiQuestionsUsed',
  transcription: 'transcriptionsUsed'
};
const DEFAULT_FREE_FEATURE_LIMIT = 2;

// Eligibility is based on Firebase Authentication's trusted account creation time.
// FREE_TRIAL_START_AT is a deployment-controlled ISO-8601 timestamp. If it is missing
// or invalid, free trials fail closed rather than being granted to existing accounts.
function isEligibleForFreeTrial(accountCreationTime, configuredStartAt) {
  const createdAt = Date.parse(accountCreationTime || '');
  const trialStartAt = Date.parse(configuredStartAt || '');
  return Number.isFinite(createdAt) &&
    Number.isFinite(trialStartAt) &&
    createdAt >= trialStartAt;
}

async function reserveFeatureUse(uid, feature, requestId) {
  const admin = await getFirebaseAdmin();
  const authUser = await admin.auth().getUser(uid);
  const trialEligible = isEligibleForFreeTrial(
    authUser.metadata && authUser.metadata.creationTime,
    process.env.FREE_TRIAL_START_AT
  );
  const db = admin.firestore();
  const configSnapshot = await db.collection('askScreenAppConfig').doc('public').get();
  const config = configSnapshot.exists ? configSnapshot.data() : {};
  const featureEnabled = !config.features || config.features[feature] !== false;
  if (!featureEnabled) {
    const error = new Error('FEATURE_DISABLED');
    error.statusCode = 403;
    error.feature = feature;
    throw error;
  }
  // The new-account AI trial is fixed at two questions. Do not let a mutable
  // dashboard setting accidentally expand or reset the lifetime allowance.
  const configuredLimit = DEFAULT_FREE_FEATURE_LIMIT;
  const ref = db.collection('askScreenAccounts').doc(uid);
  const field = FEATURE_FIELDS[feature];
  return db.runTransaction(async transaction => {
    const snapshot = await transaction.get(ref);
    const data = snapshot.exists ? snapshot.data() : {};
    // Free allowances are lifetime grants for each registered account; never reset monthly.
    const usage = data.usage || {};
    const subscription = data.subscription || {};
    const periodEnd = subscription.currentPeriodEnd;
    const periodEndMs = periodEnd && typeof periodEnd.toDate === 'function'
      ? periodEnd.toDate().getTime()
      : 0;
    // Never grant paid access without a valid, unexpired subscription end date.
    const paid = subscription.status === 'active' &&
      Number.isFinite(periodEndMs) && periodEndMs > Date.now();
    const used = getFeatureUsageCount(usage, field);
    // Older/returning accounts are never granted the new-user trial, even if their
    // Firestore usage document is missing or has been recreated.
    if (!paid && !trialEligible) {
      const error = new Error('SUBSCRIPTION_REQUIRED');
      error.statusCode = 402;
      error.feature = feature;
      throw error;
    }
    if (!paid && used >= configuredLimit) {
      const error = new Error('SUBSCRIPTION_REQUIRED');
      error.statusCode = 402;
      error.feature = feature;
      throw error;
    }
    if (!paid) {
      transaction.set(ref, {
        usage: { ...usage, [field]: used + 1 },
        updatedAt: admin.firestore.FieldValue.serverTimestamp()
      }, { merge: true });
    }
    return { paid, field };
  });
}
async function releaseFeatureUse(uid, reservation) {
  if (!reservation || reservation.paid) return;
  const admin = await getFirebaseAdmin();
  const db = admin.firestore();
  const ref = db.collection('askScreenAccounts').doc(uid);
  await db.runTransaction(async transaction => {
    const snapshot = await transaction.get(ref);
    if (!snapshot.exists) return;
    const usage = snapshot.data().usage || {};
    transaction.set(ref, {
      usage: { ...usage, [reservation.field]: Math.max(0, Number(usage[reservation.field] || 0) - 1) },
      updatedAt: admin.firestore.FieldValue.serverTimestamp()
    }, { merge: true });
  });
}
function safeJsonParse(value) {
  try { return value ? JSON.parse(value) : {}; } catch { return null; }
}

function getHeader(headers, name) {
  const target = name.toLowerCase();
  for (const [key, value] of Object.entries(headers || {})) {
    if (key.toLowerCase() === target) return String(value || '');
  }
  return '';
}

function requestIp(event) {
  return getHeader(event.headers, 'client-ip') ||
    getHeader(event.headers, 'x-nf-client-connection-ip') ||
    getHeader(event.headers, 'x-forwarded-for').split(',')[0].trim() || 'unknown';
}

function getRateLimitRetryAfterSeconds(ip) {
  const now = Date.now();
  const recent = (rateLimitMap.get(ip) || []).filter(t => now - t < RATE_WINDOW_MS);
  if (recent.length < MAX_REQUESTS_PER_WINDOW) {
    recent.push(now);
    rateLimitMap.set(ip, recent);
    if (rateLimitMap.size > 2_000) {
      for (const [key, times] of rateLimitMap) {
        if (!times.length || now - times[times.length - 1] >= RATE_WINDOW_MS) rateLimitMap.delete(key);
      }
    }
    return 0;
  }

  // The oldest request in the active window is the first one that will free a slot.
  return Math.max(1, Math.ceil((recent[0] + RATE_WINDOW_MS - now) / 1000));
}

function isCoolingDown(name) {
  const until = cooldowns.get(name) || 0;
  if (Date.now() >= until) {
    cooldowns.delete(name);
    return false;
  }
  return true;
}

function coolDown(name) {
  cooldowns.set(name, Date.now() + COOLDOWN_MS);
}

function byteLengthOfBody(event) {
  const body = event.body || '';
  if (event.isBase64Encoded) return Buffer.from(body, 'base64').length;
  return Buffer.byteLength(body, 'utf8');
}

function decodeEventBody(event) {
  if (!event.body) return '{}';
  return event.isBase64Encoded
    ? Buffer.from(event.body, 'base64').toString('utf8')
    : event.body;
}

function validBase64(data) {
  if (typeof data !== 'string' || !data.length) return false;
  if (data.length % 4 !== 0) return false;
  return /^(?:[A-Za-z0-9+/]{4})*(?:[A-Za-z0-9+/]{2}==|[A-Za-z0-9+/]{3}=)?$/.test(data);
}

const SUPPORTED_MEDIA_TYPES = new Set([
  'image/png', 'image/jpeg', 'image/webp', 'image/heic', 'image/heif', 'image/gif',
  'audio/wav', 'audio/x-wav', 'audio/mp3', 'audio/mpeg', 'audio/aiff',
  'audio/aac', 'audio/ogg', 'audio/flac', 'audio/webm', 'application/pdf', 'text/plain'
]);

function normalizeAttachment(item, label) {
  if (!item || typeof item !== 'object' || Array.isArray(item)) {
    throw new Error('INVALID_' + label.toUpperCase());
  }
  const mimeType = String(item.mimeType || '').toLowerCase().split(';')[0].trim();
  const data = item.data;
  if (!SUPPORTED_MEDIA_TYPES.has(mimeType)) throw new Error('UNSUPPORTED_ATTACHMENT_TYPE');
  if (!validBase64(data)) throw new Error('INVALID_ATTACHMENT_DATA');
  return { mimeType, data };
}

function normalizeHistory(history) {
  if (!Array.isArray(history)) return [];
  const normalized = history.slice(-MAX_HISTORY_ITEMS).map(item => {
    if (!item || typeof item.text !== 'string' || !item.text.trim()) return null;
    const role = item.role === 'model' || item.role === 'assistant' ? 'assistant' : 'user';
    return { role, content: item.text.slice(0, 20_000) };
  }).filter(Boolean);

  const merged = [];
  for (const item of normalized) {
    if (!merged.length && item.role !== 'user') continue;
    const previous = merged[merged.length - 1];
    if (previous && previous.role === item.role) previous.content += '\n' + item.content;
    else merged.push({ ...item });
  }
  return merged;
}

function normalizePayload(raw) {
  if (!raw || typeof raw !== 'object' || Array.isArray(raw)) throw new Error('INVALID_REQUEST');
  if (typeof raw.prompt !== 'string' || !raw.prompt.trim()) throw new Error('PROMPT_REQUIRED');
  const prompt = raw.prompt.trim();
  if (prompt.length > MAX_PROMPT_CHARS) throw new Error('PROMPT_TOO_LONG');

  const imagesRaw = raw.images == null ? [] : raw.images;
  const filesRaw = raw.files == null ? [] : raw.files;
  if (!Array.isArray(imagesRaw) || !Array.isArray(filesRaw)) throw new Error('INVALID_ATTACHMENTS');
  if (imagesRaw.length + filesRaw.length + (raw.audio ? 1 : 0) > MAX_ATTACHMENTS) throw new Error('TOO_MANY_ATTACHMENTS');

  const images = imagesRaw.map(x => normalizeAttachment(x, 'image'));
  const files = filesRaw.map(x => normalizeAttachment(x, 'file'));
  const audio = raw.audio == null ? null : normalizeAttachment(raw.audio, 'audio');
  if (audio && !audio.mimeType.startsWith('audio/')) throw new Error('INVALID_AUDIO_TYPE');
  if (images.some(x => !x.mimeType.startsWith('image/'))) throw new Error('INVALID_IMAGE_TYPE');

  return {
    prompt,
    history: normalizeHistory(raw.history),
    images,
    files,
    audio,
    requestedModel: typeof raw.model === 'string' ? raw.model.trim() : '',
    preferredProvider: typeof raw.preferredProvider === 'string' ? raw.preferredProvider.trim() : ''
  };
}

function geminiModelFor(payload) {
  const fallback = process.env.GEMINI_MODEL || ['gemini', '3.8', 'flash'].join('-');
  const allowed = (process.env.GEMINI_ALLOWED_MODELS || fallback)
    .split(',').map(x => x.trim()).filter(Boolean);
  return payload.requestedModel && allowed.includes(payload.requestedModel)
    ? payload.requestedModel
    : fallback;
}

function getProviders(payload) {
  const hasImages = payload.images.length > 0;
  const hasUnsupportedMedia = payload.files.length > 0 || Boolean(payload.audio);
  const providers = [];

  // Cloudflare Workers AI can incur usage charges. Keep it disabled unless the owner
  // explicitly opts in after reviewing billing. Gemini/Groq remain the configured fallbacks.
  // Keep unsupported PDF/audio payloads on Gemini, which handles those formats.
  const cloudflareEnabled = process.env.ENABLE_CLOUDFLARE_AI === 'true';
  const cfToken = cloudflareEnabled ? (process.env.CLOUDFLARE_API_TOKEN || process.env.CLOUDFLARE_API_KEY) : '';
  const accountId = process.env.CLOUDFLARE_ACCOUNT_ID;
  if (cfToken && accountId && !hasUnsupportedMedia) {
    providers.push({
      name: 'Cloudflare',
      type: 'openai',
      key: cfToken,
      url: 'https://api.cloudflare.com/client/v4/accounts/' + encodeURIComponent(accountId) + '/ai/v1/chat/completions',
      model: process.env.CLOUDFLARE_MODEL || '@cf/mistralai/mistral-small-3.1-24b-instruct'
    });
  }

  // Gemini is the first fallback for text/vision and the supported PDF/audio route.
  const geminiKeys = [
    process.env.GEMINI_API_KEY,
    process.env.GEMINI_API_KEY2,
    process.env.GEMINI_API_KEY3,
    process.env.GEMINI_API_KEY_4,
    process.env.GEMINI_API_KEY_5,
    process.env.GEMINI_API_KEY_6
  ].map(x => typeof x === 'string' ? x.trim() : '').filter(Boolean);
  if (geminiKeys.length) {
    providers.push({
      name: 'Gemini', type: 'gemini', keys: geminiKeys, model: geminiModelFor(payload)
    });
  }

  // Preserve Groq as an additional fallback for compatible text/vision requests.
  // Groq is distinct from xAI's Grok; no Grok API key is assumed or fabricated.
  const groqKey = typeof process.env.GROQ_API_KEY === 'string'
    ? process.env.GROQ_API_KEY.trim() : '';
  if (groqKey && (!hasImages || payload.images.length <= 3) && !hasUnsupportedMedia) {
    providers.push({
      name: 'Groq',
      type: 'openai',
      key: groqKey,
      url: 'https://api.groq.com/openai/v1/chat/completions',
      model: process.env.GROQ_MODEL || 'qwen/qwen3.8-27b'
    });
  }

  return hasUnsupportedMedia
    ? providers.filter(provider => provider.type === 'gemini')
    : providers;
}

function geminiContents(payload) {
  const contents = payload.history.map(turn => ({
    role: turn.role === 'assistant' ? 'model' : 'user',
    parts: [{ text: turn.content }]
  }));

  const parts = [];
  for (const media of [...payload.images, ...payload.files, ...(payload.audio ? [payload.audio] : [])]) {
    parts.push({ inlineData: { mimeType: media.mimeType, data: media.data } });
  }
  parts.push({ text: payload.prompt });

  const last = contents[contents.length - 1];
  if (last && last.role === 'user') last.parts.push(...parts);
  else contents.push({ role: 'user', parts });

  return contents;
}

function openAiMessages(payload) {
  const userContent = [{ type: 'text', text: payload.prompt }];
  for (const image of payload.images) {
    userContent.push({
      type: 'image_url',
      image_url: { url: 'data:' + image.mimeType + ';base64,' + image.data, detail: 'high' }
    });
  }
  return [
    { role: 'system', content: SYSTEM_INSTRUCTION },
    ...payload.history.map(turn => ({ role: turn.role, content: turn.content })),
    { role: 'user', content: userContent.length === 1 ? payload.prompt : userContent }
  ];
}

async function fetchJson(url, options, remainingMs) {
  const timeoutMs = Math.max(1, Math.min(PROVIDER_TIMEOUT_MS, remainingMs));
  const controller = new AbortController();
  const timer = setTimeout(() => controller.abort(), timeoutMs);
  const { deadline, ...requestOptions } = options;

  try {
    const result = await fetch(url, { ...requestOptions, signal: controller.signal });
    const text = await result.text();
    let data = {};
    try { data = text ? JSON.parse(text) : {}; }
    catch { data = { rawError: text.slice(0, 500) }; }

    if (Date.now() > (deadline || Infinity)) {
      const e = new Error('ROUTER_DEADLINE_EXCEEDED');
      e.code = 'TIMEOUT';
      throw e;
    }
    return { response: result, data, retryAfter: result.headers.get('retry-after') };
  } catch (error) {
    if (error.name === 'AbortError') {
      const e = new Error('Provider request timed out');
      e.code = 'TIMEOUT';
      throw e;
    }
    throw error;
  } finally {
    clearTimeout(timer);
  }
}

function providerError(status, data, retryAfter) {
  const message = data?.error?.message || data?.message || data?.detail || data?.rawError || ('Provider HTTP ' + status);
  const error = new Error(String(message).slice(0, 500));
  error.status = status;
  const code = data?.error?.status || data?.error?.code || data?.code || '';
  error.providerCode = String(code);
  if (retryAfter) {
    const seconds = Number(retryAfter);
    const dateDelay = Number.isNaN(seconds) ? Date.parse(retryAfter) - Date.now() : seconds * 1000;
    if (Number.isFinite(dateDelay) && dateDelay > 0) error.retryAfterMs = Math.min(dateDelay, 5_000);
  }
  return error;
}

function extractText(content) {
  if (typeof content === 'string') return content;
  if (Array.isArray(content)) return content.map(part => {
    if (typeof part === 'string') return part;
    return typeof part?.text === 'string' ? part.text : '';
  }).join('');
  return '';
}

async function callProvider(provider, payload, key, deadline) {
  const started = Date.now();
  const remaining = deadline - Date.now();
  if (remaining <= 0) {
    const e = new Error('Router deadline exceeded');
    e.code = 'TIMEOUT';
    throw e;
  }

  let url = provider.url;
  const headers = { 'Content-Type': 'application/json' };
  let body;

  if (provider.type === 'gemini') {
    url = 'https://generativelanguage.googleapis.com/v1beta/models/' +
      encodeURIComponent(provider.model) + ':generateContent';
    headers['x-goog-api-key'] = key;
    body = {
      systemInstruction: { parts: [{ text: SYSTEM_INSTRUCTION }] },
      contents: geminiContents(payload),
      generationConfig: { temperature: 0.2, topP: 0.95, maxOutputTokens: 2048 }
    };
  } else {
    headers.Authorization = 'Bearer ' + key;
    const messages = openAiMessages(payload);
    body = {
      model: provider.model,
      messages,
      temperature: 0.2,
      max_tokens: 2048,
      stream: false
    };
  }

  const { response: httpResponse, data } = await fetchJson(url, {
    method: 'POST',
    headers,
    body: JSON.stringify(body),
    deadline
  }, remaining);

  if (!httpResponse.ok) throw providerError(httpResponse.status, data, httpResponse.headers.get('retry-after'));

  let answer = '';
  let finishReason = 'STOP';
  let usageMetadata = null;

  if (provider.type === 'gemini') {
    const candidate = data?.candidates?.[0];
    answer = extractText(candidate?.content?.parts || []);
    finishReason = candidate?.finishReason || 'STOP';
    usageMetadata = data?.usageMetadata || null;

    if (!answer && data?.promptFeedback?.blockReason) {
      const e = new Error('Gemini blocked the request: ' + data.promptFeedback.blockReason);
      e.status = 422;
      throw e;
    }
  } else if (provider.type === 'cohere') {
    answer = extractText(data?.message?.content || []);
    finishReason = data?.finish_reason || 'STOP';
    usageMetadata = data?.usage || data?.meta?.tokens || null;
  } else {
    answer = extractText(data?.choices?.[0]?.message?.content || '');
    finishReason = data?.choices?.[0]?.finish_reason || 'STOP';
    usageMetadata = data?.usage || null;
  }

  if (!answer.trim()) {
    const e = new Error('Provider returned no text answer');
    e.status = 502;
    throw e;
  }

  return {
    success: true,
    answer: answer.trim(),
    model: provider.model,
    provider: provider.name,
    finishReason,
    usageMetadata,
    diagnostics: { latencyMs: Date.now() - started }
  };
}

function isInvalidGeminiKey(error) {
  const message = String(error.message || '').toLowerCase();
  const code = String(error.providerCode || '').toLowerCase();
  return error.status === 401 ||
    (error.status === 400 && (
      code.includes('api_key_invalid') ||
      message.includes('api key not valid') ||
      message.includes('invalid api key')
    ));
}

function classifyProviderFailure(error) {
  const message = String(error.message || '').toLowerCase();
  const code = String(error.providerCode || '').toLowerCase();
  if (error.status === 429 || code.includes('resource_exhausted') || message.includes('quota') || message.includes('rate limit')) return 'QUOTA_LIMIT';
  if (error.status === 402 || message.includes('insufficient credit') || message.includes('payment required') || message.includes('billing')) return 'BILLING_REQUIRED';
  if (error.status === 401 || isInvalidGeminiKey(error) || message.includes('invalid api key')) return 'INVALID_API_KEY';
  if (error.status === 403 && /quota|rate.?limit|resource.?exhausted/i.test(message + ' ' + code)) return 'QUOTA_LIMIT';
  if (error.status === 403) return 'PERMISSION_DENIED';
  if (error.status === 404 || error.status === 410) return 'MODEL_OR_ENDPOINT_UNAVAILABLE';
  if (error.code === 'TIMEOUT' || !error.status || [408, 425, 500, 502, 503, 504].includes(error.status)) return 'TEMPORARILY_UNAVAILABLE';
  return 'REQUEST_REJECTED';
}

function isGeminiKeyRotationError(error) {
  const category = classifyProviderFailure(error);
  return ['QUOTA_LIMIT', 'INVALID_API_KEY', 'TEMPORARILY_UNAVAILABLE'].includes(category) ||
    (error.status === 403 && /quota|rate.?limit|resource.?exhausted/i.test(String(error.message || '') + ' ' + String(error.providerCode || '')));
}

function shouldTryNextProvider(error) {
  if (error.code === 'TIMEOUT') return true;
  if (!error.status) return true;
  return [400, 401, 402, 403, 404, 408, 409, 410, 422, 425, 429, 500, 502, 503, 504].includes(error.status);
}


function isRetryableProviderError(error) {
  if (error.code === 'TIMEOUT' || !error.status) return true;
  return [408, 425, 429, 500, 502, 503, 504].includes(error.status);
}

function wait(ms) {
  return new Promise(resolve => setTimeout(resolve, ms));
}

async function transcribeWithCloudflare(audio, deadline) {
  const token = process.env.CLOUDFLARE_API_TOKEN || process.env.CLOUDFLARE_API_KEY;
  const accountId = process.env.CLOUDFLARE_ACCOUNT_ID;
  if (!token || !accountId) {
    const error = new Error('Cloudflare audio transcription is not configured');
    error.code = 'CLOUDFLARE_AUDIO_NOT_CONFIGURED';
    throw error;
  }

  const url = 'https://api.cloudflare.com/client/v4/accounts/' +
    encodeURIComponent(accountId) + '/ai/run/@cf/openai/whisper-large-v3-turbo';
  const remaining = deadline - Date.now();
  if (remaining <= 0) {
    const error = new Error('Router deadline exceeded before audio transcription');
    error.code = 'TIMEOUT';
    throw error;
  }

  const { response: httpResponse, data } = await fetchJson(url, {
    method: 'POST',
    headers: {
      Authorization: 'Bearer ' + token,
      'Content-Type': 'application/json'
    },
    // Workers AI Whisper REST expects JSON with a base64-encoded `audio` field.
    body: JSON.stringify({ audio: audio.data, task: 'transcribe' }),
    deadline
  }, remaining);

  if (!httpResponse.ok) throw providerError(httpResponse.status, data, httpResponse.headers.get('retry-after'));
  const transcript = data?.result?.text || data?.text || data?.result?.transcription || '';
  if (typeof transcript !== 'string' || !transcript.trim()) {
    const error = new Error('Cloudflare Whisper returned an empty transcript');
    error.status = 502;
    throw error;
  }
  return transcript.trim();
}

async function routeRequest(payload) {
  const deadline = Date.now() + ROUTER_DEADLINE_MS;
  const failures = [];
  let requestPayload = payload;

  // Cloudflare Whisper converts uploaded audio to text first. The transcript is
  // then sent through the normal Cloudflare text/vision route. If transcription
  // fails, preserve the original audio and let Gemini handle it as the fallback.
  if (payload.audio) {
    const hasCloudflare = Boolean(
      (process.env.CLOUDFLARE_API_TOKEN || process.env.CLOUDFLARE_API_KEY) &&
      process.env.CLOUDFLARE_ACCOUNT_ID
    );
    if (hasCloudflare) {
      try {
        const transcript = await transcribeWithCloudflare(payload.audio, deadline);
        requestPayload = {
          ...payload,
          audio: null,
          prompt: payload.prompt + '\n\n[Transcript from the supplied audio — preserve the speaker’s words]:\n' + transcript
        };
      } catch (error) {
        failures.push({
          provider: 'Cloudflare Whisper',
          status: error.status || error.code || 'NETWORK_ERROR',
          category: classifyProviderFailure(error),
          phase: 'audio_transcription'
        });
        console.warn('[AskScreen Router] Cloudflare audio transcription failed; trying Gemini audio fallback', {
          status: error.status || error.code || 'NETWORK_ERROR'
        });
      }
    }
  }

  let providers = getProviders(requestPayload);
  // Raw audio is only sent to Gemini when Cloudflare transcription could not
  // produce a transcript. Never silently discard an audio attachment.
  if (requestPayload.audio) providers = providers.filter(provider => provider.type === 'gemini');
  if (requestPayload.preferredProvider) {
    const preferred = payload.preferredProvider.toLowerCase();
    const index = providers.findIndex(provider => provider.name.toLowerCase() === preferred);
    if (index >= 0) providers = [providers[index], ...providers.slice(0, index), ...providers.slice(index + 1)];
  } else {
    // Prefer providers outside their cooldown window, but retain cooled providers
    // as fallbacks so one stale cooldown cannot make a request fail without a probe.
    providers.sort((a, b) => Number(isCoolingDown(a.name)) - Number(isCoolingDown(b.name)));
  }

  if (!providers.length) {
    const e = new Error(
      payload.images.length || payload.files.length || payload.audio
        ? 'NO_MULTIMODAL_PROVIDER'
        : 'NO_PROVIDER_CONFIGURED'
    );
    e.code = e.message;
    throw e;
  }

  for (const provider of providers) {
    if (Date.now() >= deadline) break;

    const isManualSelection = payload.preferredProvider &&
      provider.name.toLowerCase() === payload.preferredProvider.toLowerCase();
    // A cooldown is a priority hint, never a hard block. In serverless
    // environments a warm instance can retain a stale cooldown while a provider
    // has already recovered. Always probe compatible providers as a last resort.
    if (isManualSelection) cooldowns.delete(provider.name);

    const keys = provider.type === 'gemini' ? provider.keys : [provider.key];

    // A provider outage or timeout should move to the next provider immediately.
    // Only rotate Gemini keys for invalid-key or quota/rate-limit responses.
    providerKeyLoop: for (let index = 0; index < keys.length; index++) {
      let attempt = 0;
      while (attempt <= MAX_PROVIDER_RETRIES && Date.now() < deadline) {
        try {
          const result = await callProvider(provider, requestPayload, keys[index], deadline);
          console.info('[AskScreen Router] Provider succeeded', {
            provider: provider.name,
            model: provider.model,
            latencyMs: result.diagnostics.latencyMs,
            attempt: attempt + 1,
            failoverCount: failures.length
          });
          result.diagnostics.providerAttempts = failures;
          result.diagnostics.activeKeySlot = provider.type === 'gemini' ? index + 1 : null;
          result.diagnostics.automaticFailover = failures.length > 0;
          return result;
        } catch (error) {
          failures.push({
            provider: provider.name,
            status: error.status || error.code || 'NETWORK_ERROR',
            category: classifyProviderFailure(error),
            keySlot: provider.type === 'gemini' ? index + 1 : null,
            attempt: attempt + 1
          });
          console.warn('[AskScreen Router] Provider attempt failed', {
            provider: provider.name,
            status: error.status || error.code || 'NETWORK_ERROR',
            attempt: attempt + 1
          });

          const canRotateGeminiKey = provider.type === 'gemini' &&
            index < keys.length - 1 &&
            isGeminiKeyRotationError(error);
          if (canRotateGeminiKey) break;

          // A 5xx, network failure, or timeout is provider-wide, not key-specific.
          // Cool down this provider and continue to the next compatible provider.
          if (isRetryableProviderError(error) || error.status === 429 || error.status === 410) {
            coolDown(provider.name);
            break providerKeyLoop;
          }
          if (!shouldTryNextProvider(error)) throw error;
          coolDown(provider.name);
          break providerKeyLoop;
        }
      }
    }
  }

  console.error('[AskScreen Router] No provider completed the request', failures);
  const e = new Error('ALL_PROVIDERS_FAILED');
  e.code = 'ALL_PROVIDERS_FAILED';
  e.providerFailures = failures;
  throw e;
}

exports.handler = async function handler(event) {
  const requestId = randomUUID();
  if (event.httpMethod === 'OPTIONS') {
    return { statusCode: 204, headers: CORS_HEADERS, body: '' };
  }

  if (event.httpMethod !== 'POST') {
    return response(405, {
      success: false,
      error: 'Method not allowed. Use POST.'
    }, requestId);
  }

  const contentType = getHeader(event.headers, 'content-type').toLowerCase();
  if (!contentType.includes('application/json')) {
    return response(415, {
      success: false,
      error: 'Content-Type must be application/json.'
    }, requestId);
  }

  let bodyBytes;
  try {
    bodyBytes = byteLengthOfBody(event);
  } catch {
    return response(400, {
      success: false,
      error: 'Invalid request body.'
    }, requestId);
  }

  if (bodyBytes > MAX_BODY_BYTES) {
    return response(413, {
      success: false,
      error: 'Request is too large. Reduce attachment size and try again.'
    }, requestId);
  }

  const raw = safeJsonParse(decodeEventBody(event));
  if (!raw) {
    return response(400, {
      success: false,
      error: 'Invalid JSON request.'
    }, requestId);
  }

  let payload;
  try {
    payload = normalizePayload(raw);
  } catch (error) {
    const messages = {
      INVALID_REQUEST: 'Invalid request payload.',
      PROMPT_REQUIRED: 'Please provide a question.',
      PROMPT_TOO_LONG: 'The question is too long.',
      INVALID_ATTACHMENTS: 'Attachments must be provided as arrays.',
      TOO_MANY_ATTACHMENTS: 'Too many attachments. Maximum is 8.',
      UNSUPPORTED_ATTACHMENT_TYPE: 'One of the attached file types is not supported.',
      INVALID_ATTACHMENT_DATA: 'An attachment is empty or has invalid data.',
      INVALID_IMAGE_TYPE: 'An image attachment has an invalid media type.',
      INVALID_AUDIO_TYPE: 'The audio attachment has an invalid media type.',
      INVALID_IMAGE: 'Invalid image attachment.',
      INVALID_FILE: 'Invalid file attachment.',
      INVALID_AUDIO: 'Invalid audio attachment.'
    };

    return response(400, {
      success: false,
      error: messages[error.message] || 'Invalid attachment or request.'
    }, requestId);
  }

  let decodedUser;
  try {
    decodedUser = await verifyUser(event);
  } catch (error) {
    const status = error.statusCode || 503;
    const code = error.message === 'AUTH_NOT_CONFIGURED' ? 'AUTH_NOT_CONFIGURED' :
      (status === 401 ? 'AUTH_REQUIRED' : 'AUTH_ERROR');
    return response(status, {
      success: false,
      error: status === 401
        ? 'Please sign in to use AskScreen AI.'
        : 'Account verification is temporarily unavailable.',
      code
    }, requestId);
  }

  const feature = featureForRequest(raw);

  // Count only valid, authenticated requests so malformed requests do not use a trial.
  const retryAfterSeconds = getRateLimitRetryAfterSeconds(requestIp(event));
  if (retryAfterSeconds > 0) {
    return response(429, {
      success: false,
      error: 'Too many requests. Please wait and try again.',
      code: 'RATE_LIMITED',
      retryAfterSeconds
    }, requestId, { 'Retry-After': String(retryAfterSeconds) });
  }

  let reservation;
  try {
    reservation = await reserveFeatureUse(decodedUser.uid, feature, requestId);
  } catch (error) {
    if (error.message === 'FEATURE_DISABLED') {
      await recordAdminActivity({ uid: decodedUser.uid, email: decodedUser.email, feature, outcome: 'blocked', code: 'FEATURE_DISABLED', requestId });
      return response(403, { success: false, error: 'This feature is temporarily unavailable.', code: 'FEATURE_DISABLED', feature }, requestId);
    }
    if (error.message === 'SUBSCRIPTION_REQUIRED') {
      await recordAdminActivity({ uid: decodedUser.uid, email: decodedUser.email, feature, outcome: 'blocked', code: 'SUBSCRIPTION_REQUIRED', requestId });
      return response(402, {
        success: false,
        error: 'Your free-use allowance for this feature has been used. Subscribe to continue.',
        code: 'SUBSCRIPTION_REQUIRED',
        feature
      }, requestId);
    }
    await recordAdminActivity({ uid: decodedUser.uid, email: decodedUser.email, feature, outcome: 'error', code: error.message || 'USAGE_ERROR', requestId });
    console.error('[AskScreen Access] Usage reservation failed', { requestId, code: error.message || 'USAGE_ERROR' });
    return response(503, {
      success: false,
      error: 'We could not verify your usage allowance. Please try again.',
      code: 'USAGE_CHECK_UNAVAILABLE'
    }, requestId);
  }

  try {
    const result = await routeRequest(payload);
    await recordAdminActivity({
      uid: decodedUser.uid, email: decodedUser.email, feature, outcome: 'success',
      provider: result.provider, model: result.model, requestId
    });
    return response(200, result, requestId);
  } catch (error) {
    try { await releaseFeatureUse(decodedUser.uid, reservation); }
    catch (rollbackError) {
      console.error('[AskScreen Access] Usage rollback failed', { requestId, code: rollbackError.message || 'ROLLBACK_ERROR' });
    }
    await recordAdminActivity({ uid: decodedUser.uid, email: decodedUser.email, feature, outcome: 'error', code: error.code || 'UPSTREAM_FAILURE', requestId });
    console.error('[AskScreen Router] Request failed', { requestId, code: error.code || 'UPSTREAM_FAILURE' });

    if (error.code === 'NO_PROVIDER_CONFIGURED') {
      return response(503, {
        success: false,
        error: 'No AI provider is configured on the server.',
        code: 'NO_PROVIDER_CONFIGURED', requestId
      }, requestId);
    }

    if (error.code === 'NO_MULTIMODAL_PROVIDER') {
      return response(503, {
        success: false,
        error: 'This media type needs a compatible provider. Configure Gemini for PDFs/audio, or Cloudflare Workers AI vision for images.',
        code: 'NO_MULTIMODAL_PROVIDER', requestId
      }, requestId);
    }

    const providerFailures = Array.isArray(error.providerFailures) ? error.providerFailures : [];
    return response(503, {
      success: false,
      error: 'All compatible AI providers failed for this request. You can switch provider and retry without starting a new conversation.',
      code: 'UPSTREAM_UNAVAILABLE',
      requestId,
      providerFailures
    }, requestId);
  }
};


// Shared authenticated usage helpers for feature-only endpoints.
exports.routeRequest = routeRequest;
exports.featureForRequest = featureForRequest;
exports.verifyUser = verifyUser;
exports.reserveFeatureUse = reserveFeatureUse;
exports.isEligibleForFreeTrial = isEligibleForFreeTrial;
exports._test = { getProviders, openAiMessages, normalizePayload, classifyProviderFailure, isGeminiKeyRotationError, FEATURE_FIELDS, DEFAULT_FREE_FEATURE_LIMIT, getFeatureUsageCount, PROVIDER_TIMEOUT_MS, ROUTER_DEADLINE_MS, SYSTEM_INSTRUCTION };
