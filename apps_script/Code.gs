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

function doPost(e) {
  try {
    var folder = DriveApp.getFolderById(FOLDER_ID);
    var bytes = Utilities.base64Decode(e.parameter.file);
    var blob = Utilities.newBlob(bytes, "image/jpeg", e.parameter.filename);
    var file = folder.createFile(blob);
    return json({ status: "success", fileId: file.getId(), fileUrl: file.getUrl() });
  } catch (error) {
    return json({ status: "error", message: error.toString() });
  }
}

// Opening the URL in a browser should show this, so you can check the deployment works.
function doGet() {
  return json({ status: "ok", info: "WeSafe receiver is deployed" });
}

function json(obj) {
  return ContentService.createTextOutput(JSON.stringify(obj)).setMimeType(ContentService.MimeType.JSON);
}
