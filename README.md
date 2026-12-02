# FindIt Campus – Smart Campus Lost & Found
## Lovely Professional University (LPU)

FindIt Campus is an offline-first native Android application for Lovely Professional University (LPU) students, faculty, and campus security to report, search, match, and recover lost and found items safely across campus.

---

## 📌 Key Features

- **Authentication & LPU Domain Verification:** Secure student sign-in & registration with `@lpu.in` email verification and profile management.
- **Lost & Found Management:** Create, view, edit, and delete LOST/FOUND reports with category, campus location, and date selection.
- **Photo Picker & Image Handling:** Photo Picker integration with <=5MB image validation and Firebase Storage / ImageKit upload.
- **Offline-First Feed & Search:** Local Room SQLite cache with KSP code generation, real-time keyword search, and multi-facet filtering (category, location, status, date).
- **AI Smart Matching:** Automated semantic vector embeddings via Gemini Cloud Functions to detect and suggest matching lost & found pairs.
- **Privacy & Security Rules:** Firestore Security Rules & Cloudflare Workers restricting data access by ownership and participant UIDs.

---

## 🛠 Tech Stack

| Layer | Technology / Framework | Configuration / Version |
|---|---|---|
| **Language & Tooling** | Kotlin / KSP | Kotlin 2.0.21 / KSP 2.0.21-1.0.28 |
| **UI Toolkit** | Jetpack Compose | Material 3 (BoM 2024.09.00) |
| **Architecture** | MVVM + Repository Pattern | Coroutines / StateFlow / Flow |
| **Local Database** | Room SQLite | 2.6.1 |
| **Backend & Cloud** | Firebase (BoM 33.9.0) | Auth, Firestore, Cloud Storage, Cloud Functions (Node.js 20) |
| **Image Loading** | Coil Compose | 2.7.0 |
| **Target & Min SDK** | Android SDK | Target SDK 36 / Min SDK 26 (Android 8.0+) |

---

## ⚡ Quick Setup

### 1. Requirements
- **Android Studio:** Ladybug (2024.2.1+) or newer.
- **JDK:** JDK 17 / JDK 23 (configured in Android Studio Gradle Settings).

### 2. Firebase Configuration (`google-services.json`)
1. Download your app's `google-services.json` from the [Firebase Console](https://console.firebase.google.com/).
2. Place the configuration files in your Android project:
   - **Main / Release:** `app/google-services.json`
   - **Debug Variant:** `app/src/debug/google-services.json`

---

## 🚀 Build & Test Commands

Run these commands from the root directory in Android Studio Terminal or PowerShell:

- **Run all Android unit tests:**
  ```powershell
  ./gradlew testDebugUnitTest
  ```
- **Compile Kotlin & KSP sources:**
  ```powershell
  ./gradlew compileDebugKotlin
  ```
- **Assemble Debug APK:**
  ```powershell
  ./gradlew assembleDebug
  ```
- **Compile TypeScript Cloud Functions:**
  ```powershell
  npm --prefix functions run build
  ```

---

## 📐 Architecture & Data Contracts

- **Domain Model (`com.lpu.finditcampus.domain.model.Item`):** Central `Item` data class with status lifecycle (`ACTIVE`, `CLAIM_PENDING`, `RECOVERED`, `ARCHIVED`) and `aiAttributes: Map<String, Any>?` vector hook.
- **Predefined Locations (`CampusLocation`):** Campus landmarks (Academic Blocks, Central Library, UniMall, Hostels) with coordinates.
- **Data Privacy:** Public report feed at `/items/{itemId}`, student credentials isolated under `/users/{uid}`, and match suggestions under `/matches/{matchId}`.

> 📖 **Need deep architectural walkthroughs or release checklists?**  
> Check out [`WALKTHROUGH.md`](./WALKTHROUGH.md) for full design specifications, security rules documentation, and deployment guides.
