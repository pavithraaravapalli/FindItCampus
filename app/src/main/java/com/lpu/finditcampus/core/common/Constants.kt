package com.lpu.finditcampus.core.common

object Constants {
    const val FIREBASE_PROJECT_ID = "findit-campus-f5785"

    const val USERS_COLLECTION = "users"
    const val ITEMS_COLLECTION = "items"
    const val MATCHES_COLLECTION = "matches"
    const val CLAIMS_COLLECTION = "claims"
    const val RECOVERY_EVENTS_SUBCOLLECTION = "recoveryEvents"
    const val CONVERSATIONS_COLLECTION = "conversations"
    const val MESSAGES_SUBCOLLECTION = "messages"
    const val NOTIFICATIONS_SUBCOLLECTION = "notifications"
    const val PREFERENCES_SUBCOLLECTION = "preferences"
    const val NOTIFICATION_PREFS_DOC = "notifications"
    const val FCM_TOKENS_SUBCOLLECTION = "fcmTokens"
    const val ABUSE_REPORTS_COLLECTION = "abuseReports"
    const val CAMPUS_HELP_DESK_COLLECTION = "campusHelpDesk"
    const val HELP_DESK_CONFIG_DOC = "config"
    const val MAX_ABUSE_DETAILS_LENGTH = 500
    const val FUNCTIONS_REGION = "asia-south1"
    const val MAX_CHAT_MESSAGE_LENGTH = 500
    const val CHAT_PAGE_SIZE = 30
    const val STORAGE_ITEM_IMAGES_PATH = "item_images"
    const val STORAGE_PROFILE_IMAGES_PATH = "profile_images"

    const val DEFAULT_EMULATOR_HOST = "10.0.2.2"
    const val EMULATOR_AUTH_PORT = 9099
    const val EMULATOR_FIRESTORE_PORT = 8080
    const val EMULATOR_STORAGE_PORT = 9199
    const val EMULATOR_FUNCTIONS_PORT = 5001
    const val EMULATOR_WORKER_PORT = 8787
    const val WORKER_PURPOSE_ITEM = "item"
    const val WORKER_PURPOSE_PROFILE = "profile"

    const val MIN_PASSWORD_LENGTH = 6
    const val MAX_ITEM_TITLE_LENGTH = 100
    const val MAX_ITEM_DESCRIPTION_LENGTH = 2000
    const val MAX_IMAGE_SIZE_BYTES = 5 * 1024 * 1024 // 5 MB limit
    const val MAX_ITEM_IMAGES = 5
}
