# FindIt Campus — Local Admin & Help Desk Runbook

Firebase project: `findit-campus-f5785`

> [!CAUTION]
> **Never commit Firebase service-account JSON keys, API keys, or `.env` files into git.** Keep credential files outside the repository directory and point `GOOGLE_APPLICATION_CREDENTIALS` to that file temporarily during execution.

---

## Prerequisites

1. Build Cloud Functions TypeScript outputs so shared validators are up to date:
   ```bash
   npm --prefix functions run build
   ```
2. Install `firebase-admin` in `functions/node_modules` (already present after `npm --prefix functions install`).
3. Choose target mode:
   - **Local Emulator:** pass `--emulator` (connects to Auth `127.0.0.1:9099` / Firestore `127.0.0.1:8080`).
   - **Live Project (`findit-campus-f5785`):** download a short-lived Service Account key from **Firebase Console -> Project Settings -> Service accounts -> Generate new private key**, store it *outside* the git repo, and export:
     - PowerShell: `$env:GOOGLE_APPLICATION_CREDENTIALS="C:\secure\path\service-account.json"`
     - Bash: `export GOOGLE_APPLICATION_CREDENTIALS="/secure/path/service-account.json"`

---

## 1. Grant or Revoke the `admin: true` Custom Claim

Only users with `admin === true` in their Firebase Auth custom claims can read all `abuseReports` in Firestore Rules or call `moderateAbuseReport` / `updateHelpDeskConfig`.

Grant admin access:
```bash
node scripts/admin/set-admin-claim.mjs --email "<VERIFIED_ADMIN_EMAIL>" --grant
```

Or by UID:
```bash
node scripts/admin/set-admin-claim.mjs --uid "<FIREBASE_UID>" --grant
```

Revoke admin access:
```bash
node scripts/admin/set-admin-claim.mjs --uid "<FIREBASE_UID>" --revoke
```

Add `--emulator` when running against local Firebase Emulators.

**Note for Android device testing:** Because custom claims are cached inside Firebase ID tokens for up to 1 hour, ask the user to sign out and sign back in after updating their `admin` claim so the refreshed token takes effect immediately.

---

## 2. Configure `/campusHelpDesk/config`

Firestore rules block all client writes to `campusHelpDesk/config` (`allow create, update, delete: if false`). Supply **verified campus Lost & Found office details** (never placeholders or invented numbers):

```bash
node scripts/admin/configure-helpdesk.mjs \
  --office-name "<Official Office Name>" \
  --office-location "<Official Campus Building / Room>" \
  --office-hours "<Official Operating Hours>" \
  --support-email "<Official Campus Support Email>" \
  --support-phone "<Official Campus Support Phone>"
```

All fields are validated before writing:
- Placeholder text such as `"Not configured yet"` or `"TBD"` is rejected.
- `supportEmail` must pass email syntax validation.
- `supportPhone` must contain at least 7 digits using valid phone characters.

Alternatively, verified admins (`admin: true`) can post the exact same JSON body to the authenticated HTTPS endpoint `updateHelpDeskConfig`.
