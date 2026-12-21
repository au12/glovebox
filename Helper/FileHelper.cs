using CarCareTracker.Models;
using CsvHelper;
using System.Globalization;
using System.IO.Compression;

namespace CarCareTracker.Helper
{
    public interface IFileHelper
    {
        string GetFullFilePath(string currentFilePath, bool mustExist = true);
        Task<byte[]> GetFileBytesAsync(string fullFilePath, bool deleteFile = false);
        Task<string> GetFileTextAsync(string fullFilePath);
        string MoveFileFromTemp(string currentFilePath, string newFolder);
        bool RenameFile(string currentFilePath, string newName);
        bool DeleteFile(string currentFilePath);
        string MakeBackup();
        bool RestoreBackup(string fileName, bool clearExisting = false);
        string MakeAttachmentsExport(List<GenericReportModel> exportData);
        List<string> GetLanguages();
        List<string> GetThemes();
        Task<string> GetTheme(string themeName);
        int ClearTempFolder();
        List<string> GetTempFiles();
        int ClearUnlinkedThumbnails(List<string> linkedImages);
        int ClearUnlinkedDocuments(List<string> linkedDocuments);
        string GetWidgets();
        bool WidgetsExist();
        bool SaveWidgets(string widgetsData);
        bool DeleteWidgets();
        string WriteFileToTemp(string fileName, string data);
    }
    public class FileHelper : IFileHelper
    {
        private readonly IWebHostEnvironment _webEnv;
        private readonly ILogger<IFileHelper> _logger;
        private ILiteDBHelper _liteDB;
        private readonly CarCareTracker.Canary.CanaryStore _canaryStore;
        private readonly CarCareTracker.Logic.GoalStore _goalStore;
        private readonly CarCareTracker.Logic.IServiceCatalog _serviceCatalog;
        public FileHelper(IWebHostEnvironment webEnv, ILogger<IFileHelper> logger, ILiteDBHelper liteDB, CarCareTracker.Canary.CanaryStore canaryStore,
            CarCareTracker.Logic.GoalStore goalStore, CarCareTracker.Logic.IServiceCatalog serviceCatalog)
        {
            _webEnv = webEnv;
            _logger = logger;
            _liteDB = liteDB;
            _canaryStore = canaryStore;
            _goalStore = goalStore;
            _serviceCatalog = serviceCatalog;
        }
        public List<string> GetLanguages()
        {
            var languagePath = Path.Combine(_webEnv.ContentRootPath, "data", "translations");
            var defaultList = new List<string>() { "en_US" };
            if (Directory.Exists(languagePath))
            {
                var listOfLanguages = Directory.GetFiles(languagePath);
                if (listOfLanguages.Any())
                {
                    defaultList.AddRange(listOfLanguages.Select(x => Path.GetFileNameWithoutExtension(x)));
                }
            }
            return defaultList;
        }
        public List<string> GetThemes()
        {
            var themePath = Path.Combine(_webEnv.ContentRootPath, "data", "themes");
            var defaultList = new List<string>();
            if (Directory.Exists(themePath))
            {
                var listOfThemes = Directory.GetFiles(themePath);
                if (listOfThemes.Any())
                {
                    defaultList.AddRange(listOfThemes.Select(x => Path.GetFileNameWithoutExtension(x)));
                }
            }
            return defaultList;
        }
        public async Task<string> GetTheme(string themeName)
        {
            var themePath = Path.Combine(_webEnv.ContentRootPath, "data", "themes");
            var themeContent = string.Empty;
            if (Directory.Exists(themePath))
            {
                var listOfThemes = Directory.GetFiles(themePath);
                if (listOfThemes.Any(x=>Path.GetFileNameWithoutExtension(x) == themeName))
                {
                    string themeFile = listOfThemes.First(x => Path.GetFileNameWithoutExtension(x) == themeName);
                    themeContent = await GetFileTextAsync(themeFile);
                }
            }
            return themeContent;
        }
        public bool RenameFile(string currentFilePath, string newName)
        {
            var fullFilePath = GetFullFilePath(currentFilePath);
            if (!string.IsNullOrWhiteSpace(fullFilePath))
            {
                try
                {
                    var originalFileName = Path.GetFileNameWithoutExtension(fullFilePath);
                    var newFilePath = fullFilePath.Replace(originalFileName, newName);
                    //security: check for path traversal exploit
                    string absoluteFilePath = Path.GetFullPath(newFilePath);
                    string dataPath = Path.Combine(_webEnv.ContentRootPath, "data");
                    if (!absoluteFilePath.StartsWith(_webEnv.WebRootPath) && !absoluteFilePath.StartsWith(dataPath))
                    {
                        return false;
                    }
                    File.Move(fullFilePath, newFilePath);
                    return true;
                } 
                catch (Exception ex)
                {
                    _logger.LogError(ex.Message);
                    return false;
                }
            }
            return false;
        }
        public string GetFullFilePath(string currentFilePath, bool mustExist = true)
        {
            if (currentFilePath.StartsWith("/"))
            {
                currentFilePath = currentFilePath.Substring(1);
            }
            string dataPath = Path.Combine(_webEnv.ContentRootPath, "data");
            string oldFilePath = currentFilePath.StartsWith("defaults/") ? Path.Combine(_webEnv.WebRootPath, currentFilePath) : Path.Combine(dataPath, currentFilePath);
            //security: check for path traversal exploit
            string absoluteFilePath = Path.GetFullPath(oldFilePath);
            if (!absoluteFilePath.StartsWith(_webEnv.WebRootPath) && !absoluteFilePath.StartsWith(dataPath))
            {
                return string.Empty;
            }
            if (File.Exists(oldFilePath))
            {
                return oldFilePath;
            }
            else if (!mustExist)
            {
                return oldFilePath;
            }
            {
                return string.Empty;
            }
        }
        public async Task<byte[]> GetFileBytesAsync(string fullFilePath, bool deleteFile = false)
        {
            if (File.Exists(fullFilePath))
            {
                var fileBytes = await File.ReadAllBytesAsync(fullFilePath);
                if (deleteFile)
                {
                    File.Delete(fullFilePath);
                }
                return fileBytes;
            }
            return Array.Empty<byte>();
        }
        public async Task<string> GetFileTextAsync(string fullFilePath)
        {
            if (File.Exists(fullFilePath))
            {
                var fileText = await File.ReadAllTextAsync(fullFilePath);
                return fileText;
            }
            return string.Empty;
        }
        public bool RestoreBackup(string fileName, bool clearExisting = false)
        {
            var fullFilePath = GetFullFilePath(fileName);
            if (string.IsNullOrWhiteSpace(fullFilePath))
            {
                return false;
            }
            try
            {
                var tempPath = Path.Combine(_webEnv.ContentRootPath, "data", $"temp/{Guid.NewGuid()}");
                if (!Directory.Exists(tempPath))
                    Directory.CreateDirectory(tempPath);
                //extract zip file
                ZipFile.ExtractToDirectory(fullFilePath, tempPath);
                //copy over images and documents.
                var imagePath = Path.Combine(tempPath, "images");
                var documentPath = Path.Combine(tempPath, "documents");
                var translationPath = Path.Combine(tempPath, "translations");
                var themePath = Path.Combine(tempPath, "themes");
                var dataPath = Path.Combine(tempPath, StaticHelper.DbName);
                var widgetPath = Path.Combine(tempPath, StaticHelper.AdditionalWidgetsPath);
                var configPath = Path.Combine(tempPath, StaticHelper.LegacyUserConfigPath);
                var serverConfigPath = Path.Combine(tempPath, StaticHelper.LegacyServerConfigPath);
                if (Directory.Exists(imagePath))
                {
                    var existingPath = Path.Combine(_webEnv.ContentRootPath, "data", "images");
                    if (!Directory.Exists(existingPath))
                    {
                        Directory.CreateDirectory(existingPath);
                    }
                    else if (clearExisting)
                    {
                        var filesToDelete = Directory.GetFiles(existingPath);
                        foreach (string file in filesToDelete)
                        {
                            File.Delete(file);
                        }
                    }
                    //copy each files from temp folder to newPath
                    var filesToUpload = Directory.GetFiles(imagePath);
                    foreach (string file in filesToUpload)
                    {
                        File.Copy(file, $"{existingPath}/{Path.GetFileName(file)}", true);
                    }
                }
                if (Directory.Exists(documentPath))
                {
                    var existingPath = Path.Combine(_webEnv.ContentRootPath, "data", "documents");
                    if (!Directory.Exists(existingPath))
                    {
                        Directory.CreateDirectory(existingPath);
                    }
                    else if (clearExisting)
                    {
                        var filesToDelete = Directory.GetFiles(existingPath);
                        foreach (string file in filesToDelete)
                        {
                            File.Delete(file);
                        }
                    }
                    //copy each files from temp folder to newPath
                    var filesToUpload = Directory.GetFiles(documentPath);
                    foreach (string file in filesToUpload)
                    {
                        File.Copy(file, $"{existingPath}/{Path.GetFileName(file)}", true);
                    }
                }
                if (Directory.Exists(translationPath))
                {
                    var existingPath = Path.Combine(_webEnv.ContentRootPath, "data", "translations");
                    if (!Directory.Exists(existingPath))
                    {
                        Directory.CreateDirectory(existingPath);
                    }
                    else if (clearExisting)
                    {
                        var filesToDelete = Directory.GetFiles(existingPath);
                        foreach (string file in filesToDelete)
                        {
                            File.Delete(file);
                        }
                    }
                    //copy each files from temp folder to newPath
                    var filesToUpload = Directory.GetFiles(translationPath);
                    foreach (string file in filesToUpload)
                    {
                        File.Copy(file, $"{existingPath}/{Path.GetFileName(file)}", true);
                    }
                }
                if (Directory.Exists(themePath))
                {
                    var existingPath = Path.Combine(_webEnv.ContentRootPath, "data", "themes");
                    if (!Directory.Exists(existingPath))
                    {
                        Directory.CreateDirectory(existingPath);
                    }
                    else if (clearExisting)
                    {
                        var filesToDelete = Directory.GetFiles(existingPath);
                        foreach (string file in filesToDelete)
                        {
                            File.Delete(file);
                        }
                    }
                    //copy each files from temp folder to newPath
                    var filesToUpload = Directory.GetFiles(themePath);
                    foreach (string file in filesToUpload)
                    {
                        File.Copy(file, $"{existingPath}/{Path.GetFileName(file)}", true);
                    }
                }
                //Glovebox: CANary's files (data/canary), when the backup has them
                var canaryPath = Path.Combine(tempPath, "canary");
                if (Directory.Exists(canaryPath))
                {
                    var existingPath = Path.Combine(_webEnv.ContentRootPath, "data", "canary");
                    if (clearExisting && Directory.Exists(existingPath))
                    {
                        Directory.Delete(existingPath, true);
                    }
                    CopyFolder(canaryPath, existingPath, true);
                    //what was read before the restore no longer matches the files
                    _canaryStore.Reload();
                }
                //Glovebox: service goals (data/goals) name reminders by id, so they belong to the database they were
                //made with. A backup that brings its database brings its goals too; goals already here are kept
                //aside (data/goals.before-restore-…) rather than left pointing at someone else's reminders.
                var goalsBackup = Path.Combine(tempPath, "goals");
                var goalsHere = Path.Combine(_webEnv.ContentRootPath, "data", "goals");
                bool restoringDatabase = File.Exists(dataPath);
                if ((restoringDatabase || clearExisting) && Directory.Exists(goalsHere) && Directory.EnumerateFileSystemEntries(goalsHere).Any())
                {
                    Directory.Move(goalsHere, $"{goalsHere}.before-restore-{DateTime.Now:yyyyMMdd-HHmmss}");
                }
                if (Directory.Exists(goalsBackup))
                {
                    CopyFolder(goalsBackup, goalsHere, true);
                }
                _goalStore.Forget();
                //Glovebox: the household's own service names (data/catalog), when the backup has them
                var catalogBackup = Path.Combine(tempPath, "catalog");
                if (Directory.Exists(catalogBackup))
                {
                    var catalogHere = Path.Combine(_webEnv.ContentRootPath, "data", "catalog");
                    if (clearExisting && Directory.Exists(catalogHere))
                    {
                        Directory.Delete(catalogHere, true);
                    }
                    CopyFolder(catalogBackup, catalogHere, true);
                    _serviceCatalog.Reload();
                }
                if (File.Exists(dataPath))
                {
                    //Relinquish current DB file lock
                    _liteDB.DisposeLiteDB();
                    //data path will always exist as it is created on startup if not.
                    File.Move(dataPath, StaticHelper.DbName, true);
                }
                if (File.Exists(widgetPath))
                {
                    File.Move(widgetPath, StaticHelper.AdditionalWidgetsPath, true);
                }
                if (File.Exists(configPath))
                {
                    //check if config folder exists.
                    if (!Directory.Exists("data/config"))
                    {
                        Directory.CreateDirectory("data/config");
                    }
                    File.Move(configPath, StaticHelper.UserConfigPath, true);
                }
                if (File.Exists(serverConfigPath))
                {
                    //check if config folder exists.
                    if (!Directory.Exists("data/config"))
                    {
                        Directory.CreateDirectory("data/config");
                    }
                    File.Move(serverConfigPath, StaticHelper.ServerConfigPath, true);
                }
                return true;
            }
            catch (Exception ex)
            {
                _logger.LogError(ex, $"Error Restoring Database Backup: {ex.Message}");
                return false;
            }
        }
        public string MakeAttachmentsExport(List<GenericReportModel> exportData)
        {
            var folderName = Guid.NewGuid();
            var tempPath = Path.Combine(_webEnv.ContentRootPath, "data", $"temp/{folderName}");
            if (!Directory.Exists(tempPath))
                Directory.CreateDirectory(tempPath);
            int fileIndex = 0;
            List<AttachmentExportModel> urlAttachments = new List<AttachmentExportModel>();
            foreach (GenericReportModel reportModel in exportData)
            {
                foreach (UploadedFiles file in reportModel.Files)
                {
                    var fileToCopy = GetFullFilePath(file.Location);
                    if (File.Exists(fileToCopy))
                    {
                        var extension = Path.GetExtension(file.Location);
                        var exportFileName = file.Name.EndsWith(extension, StringComparison.OrdinalIgnoreCase)
                            ? file.Name
                            : file.Name + extension;
                        var destFileName = $"{tempPath}/{fileIndex}_{reportModel.DataType}_{reportModel.Date.ToString("yyyy-MM-dd")}_{exportFileName}";
                        File.Copy(fileToCopy, destFileName);
                        fileIndex++;
                    } else
                    {
                        //file not found, must be a URL
                        urlAttachments.Add(new AttachmentExportModel { 
                            DataType = reportModel.DataType.ToString(),
                            Date = reportModel.Date.ToString("yyyy-MM-dd"),
                            Name = file.Name,
                            Location = file.Location
                        });
                    }
                }
            }
            if (urlAttachments.Any())
            {
                //write csv file detailing all urls.
                var destFileName = $"{tempPath}/link_attachments.csv";
                using (var writer = new StreamWriter(destFileName))
                {
                    using (var csv = new CsvWriter(writer, CultureInfo.InvariantCulture))
                    {
                        //custom writer
                        StaticHelper.WriteAttachmentExportModel(csv, urlAttachments);
                    }
                    writer.Dispose();
                }
            }
            var destFilePath = $"{tempPath}.zip";
            ZipFile.CreateFromDirectory(tempPath, destFilePath);
            //delete temp directory
            Directory.Delete(tempPath, true);
            var zipFileName = $"/temp/{folderName}.zip";
            return zipFileName;
        }
        /// <summary>Glovebox: copies a folder and everything under it, skipping half-written files.</summary>
        private static void CopyFolder(string from, string to, bool overwrite)
        {
            Directory.CreateDirectory(to);
            foreach (var file in Directory.GetFiles(from))
            {
                if (file.EndsWith(".part") || file.EndsWith(".tmp"))
                {
                    continue;
                }
                File.Copy(file, Path.Combine(to, Path.GetFileName(file)), overwrite);
            }
            foreach (var folder in Directory.GetDirectories(from))
            {
                CopyFolder(folder, Path.Combine(to, Path.GetFileName(folder)), overwrite);
            }
        }
        public string MakeBackup()
        {
            var folderName = $"db_backup_{DateTime.Now.ToString("yyyy-MM-dd-HH-mm-ss")}";
            var tempPath = Path.Combine(_webEnv.ContentRootPath, "data", $"temp/{folderName}");
            var imagePath = Path.Combine(_webEnv.ContentRootPath, "data", "images");
            var documentPath = Path.Combine(_webEnv.ContentRootPath, "data", "documents");
            var translationPath = Path.Combine(_webEnv.ContentRootPath, "data", "translations");
            var themePath = Path.Combine(_webEnv.ContentRootPath, "data", "themes");
            var dataPath = StaticHelper.DbName;
            var widgetPath = StaticHelper.AdditionalWidgetsPath;
            var configPath = StaticHelper.UserConfigPath;
            var serverConfigPath = StaticHelper.ServerConfigPath;
            if (!Directory.Exists(tempPath))
                Directory.CreateDirectory(tempPath);
            if (Directory.Exists(imagePath))
            {
                var files = Directory.GetFiles(imagePath);
                foreach (var file in files)
                {
                    var newPath = Path.Combine(tempPath, "images");
                    Directory.CreateDirectory(newPath);
                    File.Copy(file, $"{newPath}/{Path.GetFileName(file)}");
                }
            }
            if (Directory.Exists(documentPath))
            {
                var files = Directory.GetFiles(documentPath);
                foreach (var file in files)
                {
                    var newPath = Path.Combine(tempPath, "documents");
                    Directory.CreateDirectory(newPath);
                    File.Copy(file, $"{newPath}/{Path.GetFileName(file)}");
                }
            }
            if (Directory.Exists(translationPath))
            {
                var files = Directory.GetFiles(translationPath);
                foreach(var file in files)
                {
                    var newPath = Path.Combine(tempPath, "translations");
                    Directory.CreateDirectory(newPath);
                    File.Copy(file, $"{newPath}/{Path.GetFileName(file)}");
                }
            }
            if (Directory.Exists(themePath))
            {
                var files = Directory.GetFiles(themePath);
                foreach (var file in files)
                {
                    var newPath = Path.Combine(tempPath, "themes");
                    Directory.CreateDirectory(newPath);
                    File.Copy(file, $"{newPath}/{Path.GetFileName(file)}");
                }
            }
            if (File.Exists(dataPath))
            {
                var newPath = Path.Combine(tempPath, "data");
                Directory.CreateDirectory(newPath);
                File.Copy(dataPath, $"{newPath}/{Path.GetFileName(dataPath)}");
            }
            if (File.Exists(widgetPath))
            {
                var newPath = Path.Combine(tempPath, "data");
                Directory.CreateDirectory(newPath);
                File.Copy(widgetPath, $"{newPath}/{Path.GetFileName(widgetPath)}");
            }
            if (File.Exists(configPath))
            {
                var newPath = Path.Combine(tempPath, "config");
                Directory.CreateDirectory(newPath);
                File.Copy(configPath, $"{newPath}/{Path.GetFileName(configPath)}");
            }
            if (File.Exists(serverConfigPath))
            {
                var newPath = Path.Combine(tempPath, "config");
                Directory.CreateDirectory(newPath);
                File.Copy(serverConfigPath, $"{newPath}/{Path.GetFileName(serverConfigPath)}");
            }
            //Glovebox: CANary's files (data/canary): settings, drive analyses and raw logs. Uploads still
            //in progress are left out; the device sends them again.
            var canaryPath = Path.Combine(_webEnv.ContentRootPath, "data", "canary");
            if (Directory.Exists(canaryPath))
            {
                CopyFolder(canaryPath, Path.Combine(tempPath, "canary"), false);
            }
            //Glovebox: service goals (data/goals) and the household's own service names (data/catalog)
            foreach (var folder in new[] { "goals", "catalog" })
            {
                var path = Path.Combine(_webEnv.ContentRootPath, "data", folder);
                if (Directory.Exists(path))
                {
                    CopyFolder(path, Path.Combine(tempPath, folder), false);
                }
            }
            var destFilePath = $"{tempPath}.zip";
            ZipFile.CreateFromDirectory(tempPath, destFilePath);
            //delete temp directory
            Directory.Delete(tempPath, true);
            return $"/temp/{folderName}.zip";
        }
        public string MoveFileFromTemp(string currentFilePath, string newFolder)
        {
            string tempPath = "temp/";
            if (string.IsNullOrWhiteSpace(currentFilePath) || !currentFilePath.StartsWith("/temp/")) //file is not in temp directory.
            {
                return currentFilePath;
            }
            if (currentFilePath.StartsWith("/"))
            {
                currentFilePath = currentFilePath.Substring(1);
            }
            string uploadPath = Path.Combine(_webEnv.ContentRootPath, "data", newFolder);
            string oldFilePath = Path.Combine(_webEnv.ContentRootPath, "data", currentFilePath);
            if (!Directory.Exists(uploadPath))
                Directory.CreateDirectory(uploadPath);
            string newFileUploadPath = oldFilePath.Replace(tempPath, newFolder);
            if (File.Exists(oldFilePath))
            {
                File.Move(oldFilePath, newFileUploadPath);
            }
            string newFilePathToReturn = "/" + currentFilePath.Replace(tempPath, newFolder);
            return newFilePathToReturn;
        }
        public bool DeleteFile(string currentFilePath)
        {
            if (currentFilePath.StartsWith("/"))
            {
                currentFilePath = currentFilePath.Substring(1);
            }
            string filePath = Path.Combine(_webEnv.ContentRootPath, "data", currentFilePath);
            if (!filePath.StartsWith(_webEnv.ContentRootPath))
            {
                return false; //path traversal
            }
            if (File.Exists(filePath))
            {
                File.Delete(filePath);
            }
            if (!File.Exists(filePath)) //verify file no longer exists.
            {
                return true;
            }
            else
            {
                return false;
            }
        }
        public int ClearTempFolder()
        {
            int filesDeleted = 0;
            var tempPath = GetFullFilePath("temp", false);
            if (Directory.Exists(tempPath))
            {
                //delete files
                var files = Directory.GetFiles(tempPath);
                foreach (var file in files)
                {
                    File.Delete(file);
                    filesDeleted++;
                }
                //delete folders
                var folders = Directory.GetDirectories(tempPath);
                foreach(var folder in folders)
                {
                    Directory.Delete(folder, true);
                    filesDeleted++;
                }
            }
            return filesDeleted;
        }
        public List<string> GetTempFiles()
        {
            var tempFiles = new List<string>();
            var tempPath = GetFullFilePath("temp", false);
            if (Directory.Exists(tempPath))
            {
                var filesInTemp = Directory.GetFiles(tempPath, "*.*", SearchOption.AllDirectories);
                foreach (var file in filesInTemp)
                {
                    tempFiles.Add(file.Replace(tempPath, string.Empty));
                }
            }
            return tempFiles;
        }
        public int ClearUnlinkedThumbnails(List<string> linkedImages)
        {
            int filesDeleted = 0;
            var imagePath = GetFullFilePath("images", false);
            if (Directory.Exists(imagePath))
            {
                var files = Directory.GetFiles(imagePath);
                foreach(var file in files)
                {
                    if (!linkedImages.Contains(Path.GetFileName(file)))
                    {
                        File.Delete(file);
                        filesDeleted++;
                    }
                }
            }
            return filesDeleted;
        }
        public int ClearUnlinkedDocuments(List<string> linkedDocuments)
        {
            int filesDeleted = 0;
            var documentPath = GetFullFilePath("documents", false);
            if (Directory.Exists(documentPath))
            {
                var files = Directory.GetFiles(documentPath);
                foreach (var file in files)
                {
                    if (!linkedDocuments.Contains(Path.GetFileName(file)))
                    {
                        File.Delete(file);
                        filesDeleted++;
                    }
                }
            }
            return filesDeleted;
        }
        public string GetWidgets()
        {
            if (File.Exists(StaticHelper.AdditionalWidgetsPath))
            {
                try
                {
                    //read file
                    var widgets = File.ReadAllText(StaticHelper.AdditionalWidgetsPath);
                    return widgets;
                }
                catch (Exception ex)
                {
                    _logger.LogError(ex.Message);
                    return string.Empty;
                }
            }
            return string.Empty;
        }
        public bool WidgetsExist()
        {
            return File.Exists(StaticHelper.AdditionalWidgetsPath);
        }
        public bool SaveWidgets(string widgetsData)
        {
            try
            {
                //Delete Widgets if exists
                DeleteWidgets();
                File.WriteAllText(StaticHelper.AdditionalWidgetsPath, widgetsData);
                return true;
            } catch (Exception ex)
            {
                _logger.LogError(ex.Message);
                return false;
            } 
        }
        public bool DeleteWidgets()
        {
            try
            {
                if (File.Exists(StaticHelper.AdditionalWidgetsPath))
                {
                    File.Delete(StaticHelper.AdditionalWidgetsPath);
                }
                return true;
            }
            catch (Exception ex)
            {
                _logger.LogError(ex.Message);
                return false;
            }
        }
        public string WriteFileToTemp(string fileName, string data)
        {
            try
            {
                //check if temp folder exists
                var tempFolder = GetFullFilePath("/temp", false);
                if (!Directory.Exists(tempFolder))
                {
                    Directory.CreateDirectory(tempFolder);
                }
                var tempFileName = $"/temp/{fileName}";
                var fullTempFileName = GetFullFilePath(tempFileName, false);
                File.WriteAllText(fullTempFileName, data);
                return tempFileName;
            } catch (Exception ex)
            {
                _logger.LogError(ex.Message);
                return string.Empty;
            }
        }
    }
}
