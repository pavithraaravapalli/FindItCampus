export const IMAGEKIT_UPLOAD_URL = "https://upload.imagekit.io/api/v1/files/upload";
export const IMAGEKIT_API_BASE_URL = "https://api.imagekit.io/v1/files";

const SAFE_FILE_ID_REGEX = /^[A-Za-z0-9_-]{1,128}$/;
const ALLOWED_OWNER_FOLDERS = ["item_images", "profile_images"];
const PURPOSE_FOLDER_MAP = new Map([
  ["item", "item_images"],
  ["profile", "profile_images"],
]);

export class ImageKitApiError extends Error {
  /**
   * @param {number} status HTTP error status to return to client.
   * @param {string} message Safe error message without leaking secrets.
   */
  constructor(status, message) {
    super(message);
    this.name = "ImageKitApiError";
    this.status = status;
  }
}

export class ImageKitUploadError extends ImageKitApiError {
  /**
   * @param {number} status HTTP error status to return to client.
   * @param {string} message Safe error message without leaking secrets.
   */
  constructor(status, message) {
    super(status, message);
    this.name = "ImageKitUploadError";
  }
}

/**
 * Ensures the ImageKit private API key is configured on the server.
 * @param {string} privateKey Raw env secret.
 * @return {string} Trimmed private key.
 */
function requirePrivateKey(privateKey) {
  const cleanPrivateKey = String(privateKey ?? "").trim();
  if (!cleanPrivateKey) {
    throw new ImageKitApiError(
      500,
      "Image storage provider is not configured on the server.",
    );
  }
  return cleanPrivateKey;
}

/**
 * Encodes HTTP Basic credentials cleanly for Cloudflare Workers & Node.js.
 * @param {string} privateKey ImageKit private key.
 * @return {string} Base64 Basic authorization header value.
 */
function buildBasicAuthHeader(privateKey) {
  const credentials = `${privateKey}:`;
  const bytes = new TextEncoder().encode(credentials);
  let binary = "";
  for (let i = 0; i < bytes.length; i++) {
    binary += String.fromCharCode(bytes[i]);
  }
  return `Basic ${btoa(binary)}`;
}

/**
 * Uploads a validated image directly to ImageKit using server-side Basic Auth.
 * Never logs or returns private keys.
 * @param {object} params Upload input and configuration.
 * @param {File} params.file Server-sanitized image File.
 * @param {string} params.fileName Safe server-generated filename.
 * @param {string} params.folder Safe server-enforced folder path.
 * @param {string} params.mimeType Verified image MIME type.
 * @param {number} params.size Verified image byte size.
 * @param {string} params.privateKey IMAGEKIT_PRIVATE_KEY secret.
 * @param {string} params.urlEndpoint IMAGEKIT_URL_ENDPOINT variable.
 * @param {typeof fetch} [params.fetchFn] Optional fetch override for tests.
 * @return {Promise<{fileId: string, name: string, filePath: string, url: string, size: number, mime: string}>} Upload metadata.
 */
export async function uploadToImageKit({
  file,
  fileName,
  folder,
  mimeType,
  size,
  privateKey,
  urlEndpoint,
  fetchFn = (...args) => globalThis.fetch(...args),
}) {
  const cleanPrivateKey = String(privateKey ?? "").trim();
  const cleanEndpoint = String(urlEndpoint ?? "").trim().replace(/\/+$/, "");

  if (!cleanPrivateKey || !cleanEndpoint) {
    throw new ImageKitUploadError(
      500,
      "Image storage provider is not configured on the server.",
    );
  }

  const outboundForm = new FormData();
  outboundForm.append("file", file, fileName);
  outboundForm.append("fileName", fileName);
  outboundForm.append("folder", folder);
  outboundForm.append("useUniqueFileName", "false");

  let response;
  try {
    response = await fetchFn(IMAGEKIT_UPLOAD_URL, {
      method: "POST",
      headers: {
        Authorization: buildBasicAuthHeader(cleanPrivateKey),
      },
      body: outboundForm,
    });
  } catch {
    throw new ImageKitUploadError(
      502,
      "Unable to reach ImageKit upload service.",
    );
  }

  const data = await response.json().catch(() => null);
  if (!response.ok || !data || typeof data !== "object") {
    const upstreamStatus = response.status === 400 ? 400 : 502;
    throw new ImageKitUploadError(
      upstreamStatus,
      "Image upload provider rejected the request.",
    );
  }

  const returnedFileId = String(data.fileId ?? "").trim();
  const returnedName = String(data.name ?? fileName).trim() || fileName;
  const returnedFilePath =
    String(data.filePath ?? `${folder}${returnedName}`).trim();
  const returnedUrl =
    String(data.url ?? "").trim() ||
    `${cleanEndpoint}${returnedFilePath.startsWith("/") ? "" : "/"}${returnedFilePath}`;
  const returnedSize =
    typeof data.size === "number" && Number.isFinite(data.size)
      ? data.size
      : size;

  if (!returnedFileId || !returnedUrl) {
    throw new ImageKitUploadError(
      502,
      "Image upload provider returned an incomplete response.",
    );
  }

  return {
    fileId: returnedFileId,
    name: returnedName,
    filePath: returnedFilePath,
    url: returnedUrl,
    size: returnedSize,
    mime: mimeType,
  };
}

/**
 * Validates that a client-supplied ImageKit fileId uses safe path characters.
 * @param {unknown} rawFileId Client-supplied file identifier.
 * @return {string} Validated fileId string.
 */
export function validateImageKitFileId(rawFileId) {
  if (
    typeof rawFileId !== "string" ||
    rawFileId !== rawFileId.trim() ||
    !SAFE_FILE_ID_REGEX.test(rawFileId)
  ) {
    throw new ImageKitApiError(400, "Missing or invalid fileId.");
  }
  return rawFileId;
}

/**
 * Validates optional `purpose` parameter ("item" or "profile") for `/delete`.
 * @param {unknown} rawPurpose Optional purpose filter.
 * @return {string | null} Expected root folder or null when unspecified.
 */
export function resolveExpectedDeleteFolder(rawPurpose) {
  if (rawPurpose === undefined || rawPurpose === null) {
    return null;
  }
  if (typeof rawPurpose !== "string") {
    throw new ImageKitApiError(400, "Invalid delete purpose.");
  }
  const normalized = rawPurpose.trim().toLowerCase();
  if (!normalized) {
    return null;
  }
  const folderRoot = PURPOSE_FOLDER_MAP.get(normalized);
  if (!folderRoot) {
    throw new ImageKitApiError(
      400,
      "Unsupported delete purpose. Allowed values: item, profile.",
    );
  }
  return folderRoot;
}

/**
 * Verifies that ImageKit's authoritative filePath belongs strictly to the
 * authenticated Firebase user's `/item_images/{uid}/` or `/profile_images/{uid}/` directory.
 * @param {string} filePath Authoritative filePath returned by ImageKit.
 * @param {string} verifiedUid Authenticated Firebase user UID.
 * @param {string | null} [expectedFolderRoot] Optional expected folder root.
 */
export function assertImageKitFileOwnership(
  filePath,
  verifiedUid,
  expectedFolderRoot = null,
) {
  const permittedFolders = expectedFolderRoot
    ? [expectedFolderRoot]
    : ALLOWED_OWNER_FOLDERS;

  let matchedPrefix = null;
  if (typeof filePath === "string") {
    for (const folderRoot of permittedFolders) {
      const candidatePrefix = `/${folderRoot}/${verifiedUid}/`;
      if (filePath.startsWith(candidatePrefix)) {
        matchedPrefix = candidatePrefix;
        break;
      }
    }
  }

  if (!matchedPrefix) {
    throw new ImageKitApiError(
      403,
      "You do not have permission to delete this image.",
    );
  }

  const relativePath = filePath.slice(matchedPrefix.length);
  const lowerRelative = relativePath.toLowerCase();
  if (
    !relativePath ||
    relativePath.includes("\\") ||
    relativePath.includes("?") ||
    relativePath.includes("#") ||
    lowerRelative.includes("%2e")
  ) {
    throw new ImageKitApiError(
      403,
      "You do not have permission to delete this image.",
    );
  }

  const segments = relativePath.split("/");
  if (segments.some((segment) => segment === "" || segment === "." || segment === "..")) {
    throw new ImageKitApiError(
      403,
      "You do not have permission to delete this image.",
    );
  }
}

/**
 * Fetches authoritative file metadata from ImageKit using server-side Basic Auth.
 * @param {object} params Metadata lookup parameters.
 * @param {string} params.fileId Validated ImageKit fileId.
 * @param {string} params.privateKey IMAGEKIT_PRIVATE_KEY secret.
 * @param {typeof fetch} [params.fetchFn] Optional fetch override for tests.
 * @return {Promise<{fileId: string, filePath: string}>} Verified metadata subset.
 */
export async function fetchImageKitFileDetails({
  fileId,
  privateKey,
  fetchFn = (...args) => globalThis.fetch(...args),
}) {
  const cleanPrivateKey = requirePrivateKey(privateKey);

  const detailsUrl = `${IMAGEKIT_API_BASE_URL}/${encodeURIComponent(fileId)}/details`;
  let response;
  try {
    response = await fetchFn(detailsUrl, {
      method: "GET",
      headers: {
        Authorization: buildBasicAuthHeader(cleanPrivateKey),
        Accept: "application/json",
      },
    });
  } catch {
    throw new ImageKitApiError(
      502,
      "Unable to reach ImageKit file metadata service.",
    );
  }

  if (response.status === 404) {
    throw new ImageKitApiError(404, "Image file not found.");
  }

  const data = await response.json().catch(() => null);
  if (!response.ok || !data || typeof data !== "object") {
    throw new ImageKitApiError(
      502,
      "Image storage provider rejected the metadata request.",
    );
  }

  const actualFilePath = typeof data.filePath === "string" ? data.filePath.trim() : "";
  if (!actualFilePath) {
    throw new ImageKitApiError(
      502,
      "Image storage provider returned an incomplete metadata response.",
    );
  }

  return {
    fileId: typeof data.fileId === "string" && data.fileId.trim() ? data.fileId.trim() : fileId,
    filePath: actualFilePath,
  };
}

/**
 * Deletes an ImageKit file by fileId using server-side HTTP Basic Auth.
 * @param {object} params Delete parameters.
 * @param {string} params.fileId Validated ImageKit fileId.
 * @param {string} params.privateKey IMAGEKIT_PRIVATE_KEY secret.
 * @param {typeof fetch} [params.fetchFn] Optional fetch override for tests.
 */
export async function deleteImageKitFile({
  fileId,
  privateKey,
  fetchFn = (...args) => globalThis.fetch(...args),
}) {
  const cleanPrivateKey = requirePrivateKey(privateKey);

  const deleteUrl = `${IMAGEKIT_API_BASE_URL}/${encodeURIComponent(fileId)}`;
  let response;
  try {
    response = await fetchFn(deleteUrl, {
      method: "DELETE",
      headers: {
        Authorization: buildBasicAuthHeader(cleanPrivateKey),
      },
    });
  } catch {
    throw new ImageKitApiError(
      502,
      "Unable to reach ImageKit file deletion service.",
    );
  }

  if (response.status === 404) {
    throw new ImageKitApiError(404, "Image file not found.");
  }

  if (!response.ok) {
    throw new ImageKitApiError(
      502,
      "Image storage provider rejected the deletion request.",
    );
  }
}

/**
 * Verifies ownership via ImageKit metadata before deleting an image file.
 * @param {object} params Deletion parameters.
 * @param {unknown} params.fileId Client-supplied fileId.
 * @param {string} params.verifiedUid Authenticated Firebase user UID.
 * @param {unknown} [params.purpose] Optional purpose ("item" | "profile") to enforce folder.
 * @param {string} params.privateKey IMAGEKIT_PRIVATE_KEY secret.
 * @param {typeof fetch} [params.fetchFn] Optional fetch override for tests.
 * @return {Promise<{deleted: true, fileId: string, filePath: string}>} Deletion confirmation.
 */
export async function deleteOwnedImageFromImageKit({
  fileId,
  verifiedUid,
  purpose = null,
  privateKey,
  fetchFn = (...args) => globalThis.fetch(...args),
}) {
  const validatedFileId = validateImageKitFileId(fileId);
  const expectedFolderRoot = resolveExpectedDeleteFolder(purpose);
  const details = await fetchImageKitFileDetails({
    fileId: validatedFileId,
    privateKey,
    fetchFn,
  });

  assertImageKitFileOwnership(details.filePath, verifiedUid, expectedFolderRoot);

  await deleteImageKitFile({
    fileId: validatedFileId,
    privateKey,
    fetchFn,
  });

  return {
    deleted: true,
    fileId: validatedFileId,
    filePath: details.filePath,
  };
}
