# FindIt Campus — Google Play Store & Production Release Guide

## 1. Store Listing Copy

- **App Name (max 30 chars):** `FindIt Campus` (13 chars)
- **Tagline:** `Lost. Found. Reunited.`
- **Short Description (max 80 chars):**
  `Find lost campus belongings, report found items and reconnect them with owners.` (79 chars)
- **Full Description (within 4000 chars):**
```text
FindIt Campus — Lost. Found. Reunited.

Misplaced your calculator, student ID card, hostel keys, or backpack on campus? Found an unattended item and want to help return it to its rightful owner? FindIt Campus helps students and campus community members report, search, and reconnect lost and found items across campus.

KEY FEATURES

• Report Lost or Found Items
Submit structured Lost or Found reports with item title, detailed description, category, campus location, date lost or found, and optional item photo.

• Search & Multi-Facet Filters
Browse separate Lost and Found feeds, search by keywords in titles and descriptions, and narrow results by category, campus location, report status, and date range.

• AI-Assisted Match Suggestions
Automatically compares active Lost and Found reports in the same category using semantic text similarity and surfaces potential matches between participants. Similarity scores indicate text closeness—always verify item details before claiming or returning an item.

• Manage Your Reports & Offline Access
Edit report details and dates anytime, mark recovered items as Recovered, or delete reports you no longer need. Cached reports remain accessible offline using local Room storage.

• Privacy & Account Controls
Verified campus email login, participant-only match access, and permanent in-app account deletion that removes your profile, submitted reports, and uploaded item photos.
```
- **Recommended Category:** `Productivity` (or `Tools` / `Education` — select based on your Play Console classification preference)
- **Tags / Keywords:** Lost and found, campus utility, student tools

---

## 2. Play Console Policy Declarations (Code-Verified)

| Section | Value / Answer | Basis in Code |
|---|---|---|
| **Contains Ads** | **No** | No ad SDKs exist in `app/build.gradle.kts` or `AndroidManifest.xml`. |
| **Target Audience** | **18+ / University Students & Staff** (not directed at children) | LPU email domain validation + university campus locations (`CampusLocation.kt`). |
| **App Access (Reviewers)** | Restricted login (requires verified campus email) | `LpuEmailValidator.kt` + Firebase email verification in `LoginViewModel.kt`. **Action required:** Create 2 verified reviewer test accounts in Firebase Auth (or allow a temporary reviewer account) and supply credentials in Play Console → App Content → App Access. |
| **Account Deletion URL** | `<YOUR_HTTPS_HOST>/delete-account.html` | Template ready at `docs/delete-account.html`; in-app deletion exists in `ProfileScreen.kt` → *Delete Account Permanently*. |
| **Privacy Policy URL** | `<YOUR_HTTPS_HOST>/privacy-policy.html` | Template ready at `docs/privacy-policy.html`. |
| **Support Email** | `<YOUR_SUPPORT_EMAIL>` | **Input required from developer.** |
| **Content Rating** | User-generated text & photos (`items`, `item_images`), no in-app messaging/ads/purchases | Complete IARC questionnaire in Play Console reflecting user-submitted Lost & Found item text/photos. |

### Data Safety Summary (Derived from Code)
- **Data collected & sent off-device:**
  - *Personal info:* Name, Email address (`users/{uid}`, Firebase Auth) — Account management, App functionality.
  - *Photos:* Optional item photos (`item_images/{ownerId}/`, Firebase Storage) — App functionality.
  - *User-generated content:* Item titles, descriptions, categories, campus location labels (`items/{itemId}`, Cloud Firestore; text only sent to Gemini API via Cloud Functions for embeddings) — App functionality.
  - *User IDs:* Firebase UID (`ownerId`, `participantIds`) — App functionality, Security/ownership enforcement.
- **Data sharing:** Shared with Google Firebase / Google Gemini API strictly as service processors to run authentication, storage, database, and text embeddings; **not** sold or shared for advertising.
- **Security & Deletion:** Encrypted in transit (HTTPS/TLS via Firebase SDKs); users can delete reports individually and permanently delete their entire account + data in-app or via the deletion webpage.

---

## 3. Release Notes (`v1.0.0`)

```text
Initial release of FindIt Campus (v1.0.0):
• Student registration and verified email login
• Lost & Found item reporting with photo upload and date selection
• Keyword search and category, location, status, and date filters
• Edit report details, update dates, and mark items as recovered
• Offline report browsing with local Room cache
• AI-assisted Lost/Found match suggestions
• In-app profile management and permanent account deletion
```

---

## 4. Tester Instructions (Internal / Closed Testing)

1. Install the app from the Play Console Internal/Closed Testing link.
2. Register or sign in with two separate test accounts (`Account A` and `Account B`). Verify emails if prompted.
3. On **Account A**, tap **+** to create a **LOST** report (e.g., `"Black Casio fx-991EX Calculator"`, Category: `Electronics`, add a photo and pick a date). Tap Submit once and confirm only one report appears.
4. Open the report → **Edit** → change the Lost date and title → save → confirm the updated date appears immediately on reopen.
5. On **Account B**, create a complementary **FOUND** report in `Electronics` (`"Found Casio Scientific Calculator"`).
6. Open **AI Match Suggestions** (sparkle icon in Feed or My Reports) on both accounts and verify the match appears, showing text similarity and allowing navigation to the matching report.
7. Mark one report as **Recovered** and confirm the AI match suggestion disappears.
8. Test offline viewing (toggle Airplane Mode and open Feed), search/filters, and **Profile → Delete Account Permanently** on a disposable test account.

---

## 5. Firebase Deployment Checklist (`findit-campus-f5785`)

*(Requires `firebase login --reauth` and your explicit approval before running.)*

1. Replace placeholder `app/google-services.json` with the real file downloaded from Firebase Console (`findit-campus-f5785`) containing **both** `com.lpu.finditcampus` and `com.lpu.finditcampus.debug`.
2. Verify `GEMINI_API_KEY` exists in Firebase Secret Manager and `FINDIT_USE_MOCK_EMBEDDINGS` is **not** set in Cloud Functions runtime env.
3. Deploy rules, indexes, and functions:
   - `firebase deploy --only firestore:rules,firestore:indexes,storage`
   - `firebase deploy --only functions:findPotentialMatches,functions:onItemUpdated,functions:onItemDeleted`
4. Verify in Firebase Console:
   - Functions region: `asia-south1`, runtime: Node.js 22
   - Secret `GEMINI_API_KEY` bound to `findPotentialMatches` and `onItemUpdated`
   - Composite indexes `items (type, category, status)` and `matches (participantIds CONTAINS, status)` status = Enabled

---

## 6. Play Console Submission Checklist

1. Create app **FindIt Campus** in Google Play Console (Default language, App, Free).
2. Upload `play_store/graphics/play_store_icon_512.png` (512×512), `play_store/graphics/feature_graphic_1024_500.png` (1024×500), and real phone screenshots captured after live Firebase connection.
3. Fill Store Listing (name, short/full description, category, support email).
4. Host `docs/privacy-policy.html` and `docs/delete-account.html` at public HTTPS URLs (with your real contact email/controller details filled in) and enter both URLs in **App content**.
5. Complete **Data Safety**, **Ads (No)**, **Target Audience**, **Content Rating**, and **App Access** (test credentials).
6. Configure local keystore (`keystore.properties` or env vars), build signed AAB (`.\gradlew.bat bundleRelease`), upload to **Internal Testing** first, then **Closed Testing** (if your Play Console account is a personal account created after Nov 13, 2023, verify Play Console's 12 opted-in testers / 14 continuous days closed-testing requirement before applying for production access).
