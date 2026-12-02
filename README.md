# FindIt Campus – Smart Campus Lost & Found
## Lovely Professional University (LPU)
### Developer 1 Implementation: Modules 1, 2 & 3

FindIt Campus is a modern native Android application built for the students, faculty, and security personnel of Lovely Professional University (LPU) to efficiently report, search, and recover lost and found belongings across the campus.

---

## 1. Project Scope & Architecture

### Developer 1 Scope (Fully Implemented & Verified):
- **Module 1: Authentication & Student Profiles**
  - Registration with LPU email domain validation (`@lpu.in`, `@lpu.co.in`, `@my.lpu.in`).
  - Debug testing whitelist strictly disabled in production builds.
  - Firebase Authentication with email verification enforcement.
  - Student Profile view and in-place name editing.
  - Account deletion with cascading purge of student reports and Firebase Storage photographs.
- **Module 2: Lost & Found Item Management**
  - Create LOST and FOUND item reports with category, campus location, and date.
  - Android Photo Picker integration with image size validation (<= 5 MB) and Firebase Storage upload.
  - Manage My Reports: list own reports, view details, edit details, and delete reports.
  - Item Details screen with ID-only navigation (`item_detail/{itemId}`).
  - Item status lifecycle enforcement (`ACTIVE`, `CLAIM_PENDING`, `RECOVERED`, `ARCHIVED`) with strict owner-only transitions.
- **Module 3: Search & Discovery**
  - Offline-first caching with Room SQLite Database (`FindItDatabase`) and KSP code generation.
  - Lost vs. Found tab filtering.
  - Real-time keyword search across item title and description.
  - Multi-facet filter bottom sheet filtering by category, campus location, and item status.
  - Active filter chips in the feed header with one-tap removal.
  - Pull-to-refresh synchronization between Cloud Firestore and local Room cache.

### Developer 2 Scope (Integration Points Ready):
- **Module 4: AI Smart Matching** (Hooks into `Item.aiAttributes: Map<String, Any>?`).
- **Module 5: Campus Location Services & Interactive Map** (Hooks into `CampusLocation`).
- **Module 6: Notifications & Claim Recovery Workflow** (Hooks into status `CLAIM_PENDING` and recovery claims).

---

## 2. Technology Stack & Requirements

| Component | Technology | Version / Configuration |
|---|---|---|
| **Language** | Kotlin | 2.0.21 |
| **Android Gradle Plugin** | AGP | 8.13.2 |
| **Annotation Processing** | KSP | 2.0.21-1.0.28 |
| **Compile & Target SDK** | Android API | 36 (Android 16 preview / Android 15 compatibility) |
| **Minimum SDK** | Android API | 26 (Android 8.0 Oreo) |
| **UI Toolkit** | Jetpack Compose | Material 3 (BoM 2024.09.00) |
| **Architecture** | MVVM + Repository Pattern | Flow / StateFlow / Coroutines |
| **Local Cache** | Room Database | 2.6.1 (SQLite) |
| **Cloud Services** | Firebase (BoM 33.9.0) | Authentication, Cloud Firestore, Firebase Storage |
| **Image Loading** | Coil Compose | 2.7.0 |
| **JDK Required** | Java Temurin / OpenJDK | JDK 17 |

---

## 3. Getting Started in Android Studio

### Prerequisites
1. **Android Studio:** Ladybug (2024.2.1+) or newer.
2. **JDK:** JDK 17 (set as Gradle JDK in Android Studio Settings -> Build, Execution, Deployment -> Build Tools -> Gradle).
3. **Android SDK:** API Level 36 SDK Platforms and Build-Tools installed via SDK Manager.

### Opening the Project
1. Extract the project ZIP to your desired location (e.g. `C:\Users\hp\AndroidStudioProjects\FindItCampus`).
2. Open Android Studio and select **File -> Open...**.
3. Select the `FindItCampus` directory and click **OK**.
4. Android Studio will automatically perform a Gradle sync.

---

## 4. Connecting Your Real Firebase Backend

> [!IMPORTANT]
> The repository includes a placeholder `app/google-services.json` so the project compiles and passes 100% of unit tests immediately without needing an active internet connection or secret credentials.

To connect your own live Firebase backend:
1. Go to the [Firebase Console](https://console.firebase.google.com/).
2. Create or open your Firebase project (e.g. `FindItCampus-LPU`).
3. Enable the following services:
   - **Authentication:** Enable **Email/Password** sign-in provider.
   - **Cloud Firestore Database:** Create database in test mode or deploy [`firestore.rules`](./firestore.rules).
   - **Firebase Storage:** Create standard storage bucket or deploy [`storage.rules`](./storage.rules).
4. In Project Settings -> General -> Your Apps, click **Add App -> Android**:
   - **Android package name:** `com.lpu.finditcampus`
   - **App nickname:** `FindItCampus`
5. Download the real `google-services.json`.
6. Replace the placeholder file at:
   ```text
   app/google-services.json
   ```
7. Rebuild and run the project!

---

## 5. Running the Tests & Building from Command Line

All commands should be executed from the project root directory:

- **Run all unit tests:**
  ```powershell
  ./gradlew testDebugUnitTest
  ```
- **Compile Kotlin and generate KSP sources:**
  ```powershell
  ./gradlew compileDebugKotlin
  ```
- **Assemble Debug APK:**
  ```powershell
  ./gradlew assembleDebug
  ```
- **Clean build directory:**
  ```powershell
  ./gradlew clean
  ```

---

## 6. Shared Contracts for Developer 2

1. **`Item` Domain Model (`com.lpu.finditcampus.domain.model.Item`):**
   ```kotlin
   data class Item(
       val itemId: String = "",
       val ownerId: String = "",
       val title: String = "",
       val description: String = "",
       val category: ItemCategory = ItemCategory.OTHER,
       val type: ItemType = ItemType.LOST,
       val images: List<ItemImage> = emptyList(),
       val location: CampusLocation = CampusLocation(),
       val reportedDate: Long = System.currentTimeMillis(),
       val status: ItemStatus = ItemStatus.ACTIVE,
       val createdAt: Long = System.currentTimeMillis(),
       val updatedAt: Long = System.currentTimeMillis(),
       val schemaVersion: Int = 1,
       val aiAttributes: Map<String, Any>? = null // Developer 2 Smart Matching
   )
   ```
2. **`CampusLocation` (`com.lpu.finditcampus.domain.model.CampusLocation`):**
   Contains predefined campus spots (Academic Blocks, Central Library, UniMall, Boys/Girls Hostels, etc.) with coordinates ready for Developer 2's interactive Google Map component.
3. **Item Status Transitions (`com.lpu.finditcampus.domain.model.ItemStatus`):**
   - `ACTIVE` -> `CLAIM_PENDING` (Triggered when Developer 2 submits a claim)
   - `CLAIM_PENDING` -> `RECOVERED` (Owner accepts claim) or `ACTIVE` (Owner rejects claim)
   - `RECOVERED` -> `ARCHIVED` (Item archived)
4. **Data Privacy Separation:**
   - Private student data: `/users/{uid}` (name, email, registration date).
   - Public campus feed: `/items/{itemId}` (item details, photographs, `ownerId`).
