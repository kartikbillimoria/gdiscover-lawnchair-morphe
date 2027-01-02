package app.morphe.extension.lawnchair;

import android.content.ComponentName;
import android.content.ContentValues;
import android.content.Context;
import android.database.sqlite.SQLiteDatabase;
import android.util.Log;
import android.view.View;
import com.android.launcher3.model.data.FolderInfo;
import com.android.launcher3.model.data.ItemInfo;
import com.android.launcher3.util.ComponentKey;
import java.util.ArrayList;
import java.util.List;

/**
 * Enables drag-and-drop reordering of icons inside Lawnchair 16 custom app drawer folders.
 *
 * Workspace folders are left completely untouched. Auto-categorized drawer folders (id == -1)
 * and single-app folders are also left untouched.
 *
 * Dragging an icon out of an open drawer folder onto the home screen (or cancelling the drag)
 * restores the original in-memory folder contents so the app stays in the drawer folder.
 *
 * Dropping an icon at a new position inside the same drawer folder persists the updated ranks
 * to Room's live `FolderItems` table and triggers Room's invalidation tracker.
 */
public final class DrawerFolderReorderHelper {
    private static Object activeDragFolder;
    private static int activeFolderId = -1;
    private static List<ItemInfo> originalOrder;
    private static List<String> originalKeys;

    private DrawerFolderReorderHelper() {
    }

    /**
     * Patched by LawnchairDrawerFolderReorderPatch.kt to call Folder.close(false) when an
     * interrupted/external drag requires resetting the folder view cleanly.
     */
    private static void closeFolder(Object folder) {
    }

    /**
     * Patched by LawnchairDrawerFolderReorderPatch.kt to call mFolderIcon.onItemsChanged(false)
     * after restoring original drawer folder items when a drag leaves the folder or is cancelled.
     */
    private static void notifyFolderIconChanged(Object folder) {
    }

    public static boolean isReorderableDrawerFolder(FolderInfo info) {
        return info != null && info.container == -1 && info.id > 0;
    }

    public static boolean isActiveDragFolder(Object folder) {
        return folder != null && folder == activeDragFolder;
    }

    public static boolean isActiveInternalDrag(Object folder, Object dragSource) {
        return folder != null && folder == activeDragFolder && dragSource == folder;
    }

    /**
     * Called from Folder.onDragStart() when `dragObject.dragSource == this` and `isInAppDrawer()`
     * is true. Returns true to let the folder stay open and handle drag-and-drop reordering
     * natively, or false to fall through to Lawnchair's stock close-on-drag behavior.
     */
    public static boolean onBeforeDragStart(Object folder, FolderInfo info, Object dragSource) {
        clearState();
        try {
            if (folder == null || dragSource != folder || !isReorderableDrawerFolder(info)) {
                return false;
            }
            ArrayList<ItemInfo> contents = info.getContents();
            if (contents == null || contents.size() < 2) {
                return false;
            }
            List<String> keys = extractComponentKeys(contents);
            if (keys.size() != contents.size()) {
                return false;
            }
            activeDragFolder = folder;
            activeFolderId = info.id;
            originalOrder = new ArrayList<>(contents);
            originalKeys = keys;
            return true;
        } catch (Throwable t) {
            Log.e(LawnchairRoomDb.TAG, "Failed to start drawer folder drag reorder", t);
            clearState();
            return false;
        }
    }

    /**
     * Called before return-void in Folder.onDropCompleted().
     */
    public static void onAfterDropCompleted(
            Object folder,
            FolderInfo info,
            View target,
            boolean success
    ) {
        if (folder == null || folder != activeDragFolder) {
            return;
        }
        final int folderId = activeFolderId;
        final List<ItemInfo> savedOrder = originalOrder;
        final List<String> savedKeys = originalKeys;
        clearState();

        try {
            if (info == null || savedOrder == null || savedKeys == null || folderId <= 0) {
                return;
            }

            if (target == folder && success) {
                ArrayList<ItemInfo> current = info.getContents();
                if (current == null || current.size() != savedOrder.size()) {
                    restoreFolderContents(folder, info, savedOrder);
                    return;
                }
                List<String> newKeys = extractComponentKeys(current);
                if (newKeys.size() != savedKeys.size()) {
                    restoreFolderContents(folder, info, savedOrder);
                    return;
                }
                for (int i = 0; i < current.size(); i++) {
                    ItemInfo item = current.get(i);
                    if (item != null) {
                        item.rank = i;
                    }
                }
                if (!newKeys.equals(savedKeys) && folder instanceof View) {
                    final Context appContext = ((View) folder).getContext().getApplicationContext();
                    new Thread(
                            () -> persistOrder(appContext, folderId, newKeys),
                            "MorpheReorderDrawerFolder"
                    ).start();
                }
            } else {
                // Drag exited to workspace/uninstall/cancel: keep the item in the drawer folder.
                restoreFolderContents(folder, info, savedOrder);
            }
        } catch (Throwable t) {
            Log.e(LawnchairRoomDb.TAG, "Failed to finalize drawer folder drag reorder", t);
            try {
                if (info != null && savedOrder != null) {
                    restoreFolderContents(folder, info, savedOrder);
                }
            } catch (Throwable ignored) {
            }
        }
    }

    /**
     * Defensive cleanup in Folder.onDragEnd() in case a drag terminates without onDropCompleted().
     */
    public static void onDragEnd(Object folder, FolderInfo info) {
        if (folder == null || folder != activeDragFolder) {
            return;
        }
        final List<ItemInfo> savedOrder = originalOrder;
        clearState();
        try {
            if (info != null && savedOrder != null) {
                restoreFolderContents(folder, info, savedOrder);
            }
        } catch (Throwable t) {
            Log.w(LawnchairRoomDb.TAG, "Failed to restore drawer folder on drag end", t);
        }
    }

    private static void restoreFolderContents(Object folder, FolderInfo info, List<ItemInfo> savedOrder) {
        ArrayList<ItemInfo> contents = info.getContents();
        if (contents != null) {
            contents.clear();
            for (int i = 0; i < savedOrder.size(); i++) {
                ItemInfo item = savedOrder.get(i);
                if (item != null) {
                    item.rank = i;
                }
                contents.add(item);
            }
        }
        try {
            if (folder instanceof View && ((View) folder).getParent() != null) {
                closeFolder(folder);
            }
        } catch (Throwable t) {
            Log.w(LawnchairRoomDb.TAG, "Failed to close drawer folder after restore", t);
        }
        try {
            notifyFolderIconChanged(folder);
        } catch (Throwable t) {
            Log.w(LawnchairRoomDb.TAG, "Failed to refresh drawer folder icon after restore", t);
        }
    }

    private static void clearState() {
        activeDragFolder = null;
        activeFolderId = -1;
        originalOrder = null;
        originalKeys = null;
    }

    private static List<String> extractComponentKeys(List<ItemInfo> items) {
        List<String> keys = new ArrayList<>(items.size());
        for (int i = 0; i < items.size(); i++) {
            ItemInfo item = items.get(i);
            if (item == null) {
                continue;
            }
            ComponentName target = item.getTargetComponent();
            if (target == null || item.user == null) {
                continue;
            }
            keys.add(new ComponentKey(target, item.user).toString());
        }
        return keys;
    }

    private static void persistOrder(Context appContext, int folderId, List<String> orderedKeys) {
        LawnchairRoomDb.DbHandle handle = null;
        long now = System.currentTimeMillis();
        try {
            handle = LawnchairRoomDb.openDatabase(appContext);
            SQLiteDatabase db = handle.db;
            String folderIdStr = Integer.toString(folderId);
            db.beginTransaction();
            try {
                for (int i = 0; i < orderedKeys.size(); i++) {
                    ContentValues cv = new ContentValues();
                    cv.put("rank", i);
                    cv.put("timestamp", now);
                    db.update(
                            LawnchairRoomDb.TABLE_FOLDER_ITEMS,
                            cv,
                            "folderId = ? AND item_info = ?",
                            new String[]{folderIdStr, orderedKeys.get(i)}
                    );
                }
                db.setTransactionSuccessful();
            } finally {
                db.endTransaction();
            }
        } catch (Throwable t) {
            Log.e(LawnchairRoomDb.TAG, "Failed to persist drawer folder item order", t);
            LawnchairRoomDb.postToast(appContext, "Couldn't save folder order");
            return;
        } finally {
            if (handle != null) {
                handle.closeIfOwned();
            }
        }
        LawnchairRoomDb.notifyChanged(appContext);
    }
}
