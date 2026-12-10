# Using phone folders granted through the system

Open the Device folders page from Settings > Advanced > Developer options > Experiments > Folder hints (Developer options exist only in the debug and performance-test builds), choose "Choose a read-only folder" or "Choose a folder to read and write", and then grant access in the Android system picker. Either grant lets Mika look for files in that folder and its subfolders and import ordinary files such as PDFs, images and spreadsheets into the current workspace. For example, after granting a "Work files" folder, you can simply ask Mika to find the expense claim form in it. When you choose read-write mode and the document provider allows writing, Mika can also create, replace or append UTF-8 text. Tapping "Remove access" revokes access to the folder; workspace copies that were already imported remain usable.

System-granted folders are independent of the phone helper's experiment switch. The tools require a device that supports the file and compute environment, and a user-present task started by the user from the UI.

## File tools

- `list_folder_files`, when the path is omitted, lists the folders the system has granted persistently. When the system can confirm the location on this phone's storage, both the settings page and the tool show that location. For example, "Download/Mika in internal storage" as the user says it can be matched to `/storage/emulated/0/Download/Mika` in `displayLocation`. The `/folders/…` identifier of the same entry is used for later file operations. When there is only a display name and there are several possible targets, the user should be asked before anything is changed. Passing a folder identifier lists at most 200 direct children and returns the writable state and a truncation flag.
- `search_device_files` searches recursively within a given folder by file name, extension or modification time. The search can scan entries beyond the list preview. When the depth, time spent, entry count or match count reaches its limit, the result states the reason for the truncation.
- `copy_device_file` copies an ordinary file as is into `/workspace/inbox/` of the current workspace and returns the actual file name and byte count. A single file is at most 200 MiB, and a file with the same name gets an added number. A virtual document must first be exported to an ordinary file by its provider.
- `read_file`: accepts a `/folders/…` identifier returned by the list, reads text paged by bytes, and also returns the SHA-256 of the whole file.
- `write_file`: can create, replace or append text. Creating a file passes no version; an existing file must be given the expectedSha256 returned by the last read, and nothing is written if the versions do not match.
- `share_file`: saves a text file generated in the workspace to the location given by folderPath; an existing target likewise requires expectedSha256. Without folderPath, the existing behaviour (Downloads folder and file card) is kept.

Scripts work on the `/workspace/…` copy returned after import. To read or write text directly in a granted folder, pass the `/folders/…` identifier returned by the list to the file tools. Each text read or written in place is at most 1 MiB.

## Implementation and limits

Access comes from Android's persistable URI permissions and is verified on every use; UI actions, writes and revocations run serially under the same process lock. A revocation waits for writes that have already started to finish, and later operations are refused. A lookup inside a folder checks at most 2000 entries, writes are refused when file names are duplicated, and the target is never chosen by guessing a path.

Before an update, the version of the original is checked, and after the write it is read back for verification. Android document providers have no general atomic replace interface: when a write fails, Mika tries to restore the old content or delete the leftover from a file newly created in this write; when the restore fails, it reports clearly that the file may have changed and does not falsely report success. The hash check can detect changes made after the read, but it cannot stop another app from editing the same file between the last check and the write.

Import uses streaming copy and reuses the space check and failure cleanup of workspace attachments. How long access to a remote document provider takes depends on that provider's own response.

## Verification

Local tests cover tool routing, paging of Chinese text, version parameters, the export branch, path checks, size limits, and the fact that remote and unattended tasks have no access. Existing workspace tools, folder grants, resource checks and prompt checks are regression-tested together.

`GrantedFolderFilesDeviceTest` uses the real system picker and a dedicated MikaFolderTest645 folder, and covers grant persistence, read-only grants, version checks and export for Markdown, searching files beyond the list preview, importing a binary file larger than 1 MiB, and revoking the grant within the same task. Before the run, create the empty dedicated folder; during the run, choose it in the system picker; afterwards, clean up the test files.

<!-- Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md. -->
