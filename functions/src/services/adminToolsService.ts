import {getApps, initializeApp} from "firebase-admin/app";
import {FieldValue, getFirestore} from "firebase-admin/firestore";
import {WorkflowError} from "./workflowUtils";

if (getApps().length === 0) {
  initializeApp();
}

const db = getFirestore();

export interface HelpDeskConfigInput {
  officeName: string;
  officeLocation: string;
  officeHours: string;
  supportEmail: string;
  supportPhone: string;
}

const EMAIL_REGEX = /^[^\s@]+@[^\s@]+\.[^\s@]{2,}$/;
const PHONE_ALLOWED_CHARS = /^[+\d\s().-]+$/;

/**
 * Checks whether a config value is an unconfigured placeholder string.
 * @param {string} value Candidate field value.
 * @return {boolean} True when value is a known placeholder.
 */
function isPlaceholderValue(value: string): boolean {
  const lower = value.trim().toLowerCase();
  return (
    lower === "not configured yet" ||
    lower === "tbd" ||
    lower === "na" ||
    lower === "n/a" ||
    lower === "placeholder"
  );
}

/**
 * Validates Campus Help Desk configuration fields before writing to Firestore.
 * @param {Partial<HelpDeskConfigInput>} input Candidate configuration values.
 * @return {HelpDeskConfigInput} Trimmed and validated configuration object.
 */
export function validateHelpDeskConfig(
  input: Partial<HelpDeskConfigInput>,
): HelpDeskConfigInput {
  const officeName = String(input.officeName ?? "").trim();
  const officeLocation = String(input.officeLocation ?? "").trim();
  const officeHours = String(input.officeHours ?? "").trim();
  const supportEmail = String(input.supportEmail ?? "").trim();
  const supportPhone = String(input.supportPhone ?? "").trim();

  if (
    officeName.length < 2 ||
    officeName.length > 120 ||
    isPlaceholderValue(officeName)
  ) {
    throw new WorkflowError(
      400,
      "officeName must be a valid non-placeholder string (2..120 chars).",
    );
  }
  if (
    officeLocation.length < 2 ||
    officeLocation.length > 200 ||
    isPlaceholderValue(officeLocation)
  ) {
    throw new WorkflowError(
      400,
      "officeLocation must be a valid non-placeholder string (2..200 chars).",
    );
  }
  if (
    officeHours.length < 2 ||
    officeHours.length > 120 ||
    isPlaceholderValue(officeHours)
  ) {
    throw new WorkflowError(
      400,
      "officeHours must be a valid non-placeholder string (2..120 chars).",
    );
  }
  if (
    !EMAIL_REGEX.test(supportEmail) ||
    supportEmail.length > 160 ||
    isPlaceholderValue(supportEmail)
  ) {
    throw new WorkflowError(400, "supportEmail must be a valid email address.");
  }

  const digitCount = supportPhone.replace(/\D/g, "").length;
  if (
    supportPhone.length < 7 ||
    supportPhone.length > 25 ||
    !PHONE_ALLOWED_CHARS.test(supportPhone) ||
    digitCount < 7 ||
    isPlaceholderValue(supportPhone)
  ) {
    throw new WorkflowError(
      400,
      "supportPhone must be a valid phone number containing 7+ digits.",
    );
  }

  return {
    officeName,
    officeLocation,
    officeHours,
    supportEmail,
    supportPhone,
  };
}

/**
 * Allows verified admins (admin === true custom claim) to update
 * campusHelpDesk/config safely.
 * @param {string} adminUid Authenticated caller UID.
 * @param {boolean} isAdmin True only when decoded ID token has admin claim.
 * @param {Partial<HelpDeskConfigInput>} input Configuration values.
 * @return {Promise<HelpDeskConfigInput>} Saved configuration values.
 */
export async function processUpdateHelpDeskConfig(
  adminUid: string,
  isAdmin: boolean,
  input: Partial<HelpDeskConfigInput>,
): Promise<HelpDeskConfigInput> {
  if (!adminUid.trim()) {
    throw new WorkflowError(401, "Authentication is required.");
  }
  if (!isAdmin) {
    throw new WorkflowError(403, "Admin custom claim is required.");
  }

  const validated = validateHelpDeskConfig(input);
  await db
    .collection("campusHelpDesk")
    .doc("config")
    .set(
      {
        ...validated,
        updatedBy: adminUid.trim(),
        updatedAt: FieldValue.serverTimestamp(),
      },
      {merge: true},
    );

  return validated;
}
