#!/usr/bin/env node
/**
 * Local operator script to grant or revoke the `admin: true` custom claim
 * for FindIt Campus (`findit-campus-f5785`).
 *
 * Security:
 * - Never embeds credentials or API keys.
 * - Requires GOOGLE_APPLICATION_CREDENTIALS (live) OR `--emulator`
 *   with FIREBASE_AUTH_EMULATOR_HOST (local testing only).
 *
 * Usage:
 *   node scripts/admin/set-admin-claim.mjs --uid <UID> --grant
 *   node scripts/admin/set-admin-claim.mjs --email <EMAIL> --grant
 *   node scripts/admin/set-admin-claim.mjs --uid <UID> --revoke
 *   node scripts/admin/set-admin-claim.mjs --uid <UID> --grant --emulator
 */
import process from "node:process";
import { initializeApp } from "firebase-admin/app";
import { getAuth } from "firebase-admin/auth";

const PROJECT_ID = "findit-campus-f5785";

function parseArgs(argv) {
  const args = {};
  for (let i = 0; i < argv.length; i++) {
    const token = argv[i];
    if (!token.startsWith("--")) continue;
    const key = token.slice(2);
    if (["grant", "revoke", "emulator", "help"].includes(key)) {
      args[key] = true;
    } else if (i + 1 < argv.length && !argv[i + 1].startsWith("--")) {
      args[key] = argv[++i];
    }
  }
  return args;
}

function printUsageAndExit(code = 1) {
  console.error(
    "Usage: node scripts/admin/set-admin-claim.mjs (--uid <UID> | --email <EMAIL>) (--grant | --revoke) [--emulator]"
  );
  process.exit(code);
}

async function main() {
  const args = parseArgs(process.argv.slice(2));
  if (args.help) printUsageAndExit(0);

  const uidArg = String(args.uid ?? "").trim();
  const emailArg = String(args.email ?? "").trim();
  const grant = Boolean(args.grant);
  const revoke = Boolean(args.revoke);
  const useEmulator = Boolean(args.emulator);

  if ((!uidArg && !emailArg) || (uidArg && emailArg) || grant === revoke) {
    printUsageAndExit(1);
  }

  if (useEmulator) {
    process.env.FIREBASE_AUTH_EMULATOR_HOST =
      process.env.FIREBASE_AUTH_EMULATOR_HOST || "127.0.0.1:9099";
    process.env.GCLOUD_PROJECT = PROJECT_ID;
  } else if (!process.env.GOOGLE_APPLICATION_CREDENTIALS) {
    console.error(
      "ERROR: GOOGLE_APPLICATION_CREDENTIALS must point to a local service account JSON file (outside git), or pass --emulator."
    );
    process.exit(1);
  }

  initializeApp({ projectId: PROJECT_ID });
  const auth = getAuth();

  const userRecord = uidArg
    ? await auth.getUser(uidArg)
    : await auth.getUserByEmail(emailArg);

  const existingClaims = userRecord.customClaims ?? {};
  const nextClaims = { ...existingClaims };
  if (grant) {
    nextClaims.admin = true;
  } else {
    delete nextClaims.admin;
  }

  await auth.setCustomUserClaims(userRecord.uid, nextClaims);

  console.log(
    JSON.stringify({
      projectId: PROJECT_ID,
      mode: useEmulator ? "emulator" : "live",
      uid: userRecord.uid,
      admin: grant,
    })
  );
}

main().catch((err) => {
  console.error("Failed to update admin claim:", err?.message ?? err);
  process.exit(1);
});
