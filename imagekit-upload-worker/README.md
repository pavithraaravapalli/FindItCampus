# FindIt Campus — ImageKit Secure Upload Worker

Separate Cloudflare Worker backend that verifies Firebase ID tokens for project `findit-campus-f5785`, validates uploaded images (MIME type, magic bytes, and <= 5 MB size), enforces user-scoped folders (`/item_images/{verifiedUid}/`), and uploads files server-side to ImageKit.

## Endpoints

- `GET /health` — Lightweight readiness probe (`{"status":"ok"}`); exposes no secrets or configuration.
- `POST /upload` — Authenticated single-image upload (`multipart/form-data`, optional `purpose`: `"item"` default or `"profile"`) returning `{ fileId, name, filePath, url, size, mime }`.
- `POST /delete` — Authenticated JSON endpoint (`{"fileId": "...", "purpose"?: "item" | "profile"}`) that checks ImageKit file metadata and deletes the image only if its authoritative `filePath` is inside `/item_images/{verifiedUid}/` or `/profile_images/{verifiedUid}/`.

## Required Worker Secrets & Variables

- `FIREBASE_PROJECT_ID`: `findit-campus-f5785` (configured in `wrangler.toml` `[vars]`).
- `IMAGEKIT_URL_ENDPOINT`: ImageKit delivery endpoint (e.g., `https://ik.imagekit.io/<your_imagekit_id>`).
- `IMAGEKIT_PRIVATE_KEY`: ImageKit Private API Key (**must** be stored via `wrangler secret put` or `.dev.vars`, never committed).
- `IMAGEKIT_PUBLIC_KEY` *(optional)*: Only needed if extending later for client-side params.

## Local Setup & Testing

```bash
cd imagekit-upload-worker
npm test
```

Run locally with Wrangler (after installing Wrangler globally or in a separate tool environment and copying `.dev.vars.example` to `.dev.vars`):

```bash
cp .dev.vars.example .dev.vars
# Edit .dev.vars with real ImageKit credentials locally (never commit .dev.vars)
npx wrangler dev
```

## Deployment Instructions (When Ready)

1. Authenticate with Cloudflare:
   ```bash
   npx wrangler login
   ```
2. Set Worker secrets and variables securely:
   ```bash
   npx wrangler secret put IMAGEKIT_PRIVATE_KEY
   npx wrangler secret put IMAGEKIT_URL_ENDPOINT
   ```
3. Deploy:
   ```bash
   npx wrangler deploy
   ```
