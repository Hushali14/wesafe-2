/**
 * WeSafe - Google Drive receiver
 *
 * The app POSTs two form fields:  filename  and  file (the JPEG, base64 encoded).
 * This script saves the picture into one Drive folder and answers with JSON that
 * contains  "status":"success"  (the app looks for that word).
 *
 * Setup:
 *   1. Create a folder in Google Drive and copy its ID from the URL:
 *        https://drive.google.com/drive/folders/<THIS_PART_IS_THE_ID>
 *   2. Go to script.google.com -> New project -> paste this file, set FOLDER_ID below.
 *   3. Deploy -> New deployment -> type "Web app"
 *        Execute as: Me        Who has access: Anyone
 *   4. Copy the Web app URL (ends in /exec) into the WeSafe app.
 *
 * Note: "Anyone" means anyone who knows the long secret URL can upload files into
 * your folder. Keep the URL private; create a new deployment if it leaks.
 */
var FOLDER_ID = "PASTE_YOUR_FOLDER_ID_HERE";

// Keep all uploaded photos until the folder reaches this size (in MB), then move
// the oldest photos to Drive Trash first. Set to 0 to disable automatic cleanup.
var MAX_FOLDER_MB = 100;

function doPost(e) {
  try {
    if (!FOLDER_ID || FOLDER_ID === "PASTE_YOUR_FOLDER_ID_HERE") {
      return json({ status: "error", message: "FOLDER_ID is not configured in Code.gs" });
    }
    var params = (e && e.parameter) ? e.parameter : {};
    var folder = DriveApp.getFolderById(FOLDER_ID);

    // Health/write check triggered by "Test Drive link" in the WeSafe app.
    if (params.action === "test") {
      return json({
        status: "success",
        info: "WeSafe receiver is connected",
        folderName: folder.getName(),
        maxFolderMb: MAX_FOLDER_MB
      });
    }

    if (!params.file) {
      return json({ status: "error", message: "Missing 'file' parameter" });
    }
    var filename = params.filename || ("wesafe_" + new Date().getTime() + ".jpg");
    var bytes = Utilities.base64Decode(params.file);
    var blob = Utilities.newBlob(bytes, "image/jpeg", filename);
    var file = folder.createFile(blob);
    var pruned = enforceFolderLimit(folder, file.getId());

    return json({
      status: "success",
      fileId: file.getId(),
      fileUrl: file.getUrl(),
      prunedCount: pruned
    });
  } catch (error) {
    return json({ status: "error", message: error.toString() });
  }
}

function enforceFolderLimit(folder, keepFileId) {
  if (MAX_FOLDER_MB <= 0) return 0;
  var limitBytes = MAX_FOLDER_MB * 1024 * 1024;
  var iter = folder.getFiles();
  var entries = [];
  var totalBytes = 0;

  while (iter.hasNext()) {
    var f = iter.next();
    var size = f.getSize();
    totalBytes += size;
    entries.push({
      file: f,
      id: f.getId(),
      size: size,
      created: f.getDateCreated().getTime()
    });
  }

  if (totalBytes <= limitBytes) return 0;

  entries.sort(function (a, b) {
    return a.created - b.created;
  });

  var pruned = 0;
  for (var i = 0; i < entries.length && totalBytes > limitBytes; i++) {
    if (entries[i].id === keepFileId) continue;
    entries[i].file.setTrashed(true);
    totalBytes -= entries[i].size;
    pruned++;
  }
  return pruned;
}

// Opening the URL in a browser should show this, so you can check the deployment works.
function doGet() {
  return json({ status: "ok", info: "WeSafe receiver is deployed" });
}

function json(obj) {
  return ContentService.createTextOutput(JSON.stringify(obj)).setMimeType(ContentService.MimeType.JSON);
}
