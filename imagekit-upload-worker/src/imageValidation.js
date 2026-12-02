export const MAX_IMAGE_BYTES = 5 * 1024 * 1024; // 5 MB
export const MAX_REQUEST_BYTES = MAX_IMAGE_BYTES + 256 * 1024; // 5 MB + multipart boundary overhead

const ALLOWED_MIME_TYPES = new Map([
  ["image/jpeg", "jpg"],
  ["image/png", "png"],
  ["image/webp", "webp"],
]);

const ALLOWED_UPLOAD_FOLDERS = new Map([
  ["item", "item_images"],
  ["profile", "profile_images"],
]);

/**
 * Resolves a validated client upload purpose into a fixed root folder name.
 * Defaults to "item_images" when omitted so existing callers keep working.
 * @param {FormDataEntryValue | null} rawPurpose Form field value for `purpose`.
 * @return {string} Validated folder root ("item_images" or "profile_images").
 */
export function resolveUploadFolderRoot(rawPurpose) {
  if (rawPurpose === null || rawPurpose === undefined) {
    return "item_images";
  }
  if (typeof rawPurpose !== "string") {
    throw new UploadValidationError(400, "Invalid upload purpose.");
  }
  const normalized = rawPurpose.trim().toLowerCase();
  if (!normalized) {
    return "item_images";
  }
  const folderRoot = ALLOWED_UPLOAD_FOLDERS.get(normalized);
  if (!folderRoot) {
    throw new UploadValidationError(
      400,
      "Unsupported upload purpose. Allowed values: item, profile.",
    );
  }
  return folderRoot;
}

export class UploadValidationError extends Error {
  /**
   * @param {number} status HTTP error code.
   * @param {string} message Client-facing validation failure message.
   */
  constructor(status, message) {
    super(message);
    this.name = "UploadValidationError";
    this.status = status;
  }
}

/**
 * Sniffs magic bytes to verify the uploaded binary matches JPEG, PNG, or WebP.
 * @param {Uint8Array} bytes File content bytes.
 * @return {string | null} Detected MIME type or null.
 */
export function detectImageMimeFromBytes(bytes) {
  if (!(bytes instanceof Uint8Array) || bytes.length < 12) {
    return null;
  }

  // JPEG: FF D8 FF
  if (bytes[0] === 0xff && bytes[1] === 0xd8 && bytes[2] === 0xff) {
    return "image/jpeg";
  }

  // PNG: 89 50 4E 47 0D 0A 1A 0A
  if (
    bytes[0] === 0x89 &&
    bytes[1] === 0x50 &&
    bytes[2] === 0x4e &&
    bytes[3] === 0x47 &&
    bytes[4] === 0x0d &&
    bytes[5] === 0x0a &&
    bytes[6] === 0x1a &&
    bytes[7] === 0x0a
  ) {
    return "image/png";
  }

  // WebP: "RIFF" .... "WEBP"
  if (
    bytes[0] === 0x52 &&
    bytes[1] === 0x49 &&
    bytes[2] === 0x46 &&
    bytes[3] === 0x46 &&
    bytes[8] === 0x57 &&
    bytes[9] === 0x45 &&
    bytes[10] === 0x42 &&
    bytes[11] === 0x50
  ) {
    return "image/webp";
  }

  return null;
}

/**
 * Extracts and strictly validates a single image upload from multipart/form-data.
 * Ignores any client-provided folder, fileName, or ownerId values.
 * @param {Request} request Incoming HTTP request.
 * @param {string} verifiedUid Authenticated Firebase UID.
 * @return {Promise<{file: File, fileName: string, folder: string, mimeType: string, size: number}>} Validated descriptor.
 */
export async function extractAndValidateImageUpload(request, verifiedUid) {
  const contentType = request.headers.get("content-type") ?? "";
  if (!contentType.toLowerCase().includes("multipart/form-data")) {
    throw new UploadValidationError(
      400,
      "Content-Type must be multipart/form-data.",
    );
  }

  const rawLength = request.headers.get("content-length");
  if (rawLength !== null) {
    const parsedLength = Number(rawLength);
    if (!Number.isFinite(parsedLength) || parsedLength <= 0) {
      throw new UploadValidationError(400, "Invalid Content-Length header.");
    }
    if (parsedLength > MAX_REQUEST_BYTES) {
      throw new UploadValidationError(
        413,
        "Upload payload exceeds the 5 MB image limit.",
      );
    }
  }

  let formData;
  try {
    formData = await request.formData();
  } catch {
    throw new UploadValidationError(400, "Malformed multipart/form-data body.");
  }

  const folderRoot = resolveUploadFolderRoot(formData.get("purpose"));
  const uploadedFiles = [];
  for (const [, value] of formData.entries()) {
    if (value && typeof value === "object" && typeof value.arrayBuffer === "function") {
      uploadedFiles.push(value);
    }
  }

  if (uploadedFiles.length === 0) {
    throw new UploadValidationError(400, "No image file provided in request.");
  }
  if (uploadedFiles.length > 1) {
    throw new UploadValidationError(
      400,
      "Only one image file may be uploaded per request.",
    );
  }

  const file = uploadedFiles[0];
  if (typeof file.size !== "number" || file.size <= 0) {
    throw new UploadValidationError(400, "Uploaded image file is empty.");
  }
  if (file.size > MAX_IMAGE_BYTES) {
    throw new UploadValidationError(
      413,
      "Image exceeds the maximum permitted size of 5 MB.",
    );
  }

  const declaredMime = String(file.type ?? "").trim().toLowerCase();
  if (!ALLOWED_MIME_TYPES.has(declaredMime)) {
    throw new UploadValidationError(
      415,
      "Unsupported image format. Only JPEG, PNG, and WebP are allowed.",
    );
  }

  const buffer = await file.arrayBuffer();
  if (buffer.byteLength <= 0) {
    throw new UploadValidationError(400, "Uploaded image file is empty.");
  }
  if (buffer.byteLength > MAX_IMAGE_BYTES) {
    throw new UploadValidationError(
      413,
      "Image exceeds the maximum permitted size of 5 MB.",
    );
  }

  const bytes = new Uint8Array(buffer);
  const detectedMime = detectImageMimeFromBytes(bytes);
  if (!detectedMime || detectedMime !== declaredMime) {
    throw new UploadValidationError(
      415,
      "Image contents do not match a supported JPEG, PNG, or WebP signature.",
    );
  }

  const extension = ALLOWED_MIME_TYPES.get(declaredMime);
  const fileName = `${crypto.randomUUID()}.${extension}`;
  const folder = `/${folderRoot}/${verifiedUid}/`;
  const sanitizedFile = new File([bytes], fileName, {type: declaredMime});

  return {
    file: sanitizedFile,
    fileName,
    folder,
    mimeType: declaredMime,
    size: bytes.byteLength,
  };
}
