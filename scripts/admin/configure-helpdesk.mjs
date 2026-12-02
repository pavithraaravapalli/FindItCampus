#!/usr/bin/env node
/**
 * Local operator script to configure `/campusHelpDesk/config` in Firestore
 * using verified campus details supplied by the administrator.
 *
 * Never invents or bundles default office addresses, emails, phone numbers,
 * or opening hours. All values must be supplied explicitly and validated.
 *
 * Usage:
 *   node scripts/admin/configure-helpdesk.mjs \
 *     --office-name "<Official Office Name>" \
 *     --office-location "<Official Campus Room/Block>" \
 *     --office-hours "<Official Hours>" \
 *     --support-email "<Official Support Email>" \
 *     --support-phone "<Official Support Phone>" \
 *     [--emulator]
 */
import process from "node:process";
import { initializeApp } from "firebase-admin/app";
import { FieldValue, getFirestore } from "firebase-admin/firestore";
import { validateHelpDeskConfig } from "../../functions/lib/index.js";

const PROJECT_ID = "findit-campus-f5785";

function parseArgs(argv) {
  const args = {};
  for (let i = 0; i < argv.length; i++) {
    const token = argv[i];
    if (!token.startsWith("--")) continue;
    const key = token.slice(2);
    if (["emulator", "help"].includes(key)) {
      args[key] = true;
    } else if (i + 1 < argv.length && !argv[i + 1].startsWith("--")) {
      args[key] = argv[++i];
    }
  }
  return args;
}

function printUsageAndExit(code = 1) {
  console.error(
    [
      "Usage: node scripts/admin/configure-helpdesk.mjs",
      '  --office-name "<Official Office Name>"',
      '  --office-location "<Official Location>"',
      '  --office-hours "<Official Hours>"',
      '  --support-email "<Official Email>"',
      '  --support-phone "<Official Phone>"',
      "  [--updated-by <ADMIN_UID>] [--emulator]",
    ].join("\n")
  );
  process.exit(code);
}

async function main() {
  const args = parseArgs(process.argv.slice(2));
  if (args.help) printUsageAndExit(0);

  const useEmulator = Boolean(args.emulator);
  if (useEmulator) {
    process.env.FIRESTORE_EMULATOR_HOST =
      process.env.FIRESTORE_EMULATOR_HOST || "127.0.0.1:8080";
    process.env.GCLOUD_PROJECT = PROJECT_ID;
  } else if (!process.env.GOOGLE_APPLICATION_CREDENTIALS) {
    console.error(
      "ERROR: GOOGLE_APPLICATION_CREDENTIALS must point to a local service account JSON file (outside git), or pass --emulator."
    );
    process.exit(1);
  }

  let validated;
  try {
    validated = validateHelpDeskConfig({
      officeName: args["office-name"],
      officeLocation: args["office-location"],
      officeHours: args["office-hours"],
      supportEmail: args["support-email"],
      supportPhone: args["support-phone"],
    });
  } catch (err) {
    console.error("Validation error:", err?.message ?? err);
    printUsageAndExit(1);
  }

  initializeApp({ projectId: PROJECT_ID });
  const db = getFirestore();
  await db
    .collection("campusHelpDesk")
    .doc("config")
    .set(
      {
        ...validated,
        updatedBy: String(args["updated-by"] ?? "local-admin-cli").trim(),
        updatedAt: FieldValue.serverTimestamp(),
      },
      { merge: true }
    );

  console.log(
    JSON.stringify({
      projectId: PROJECT_ID,
      mode: useEmulator ? "emulator" : "live",
      document: "campusHelpDesk/config",
      saved: validated,
    })
  );
}

main().catch((err) => {
  console.error("Failed to configure Help Desk:", err?.message ?? err);
  process.exit(1);
});
