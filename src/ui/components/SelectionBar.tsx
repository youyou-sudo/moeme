// Gallery-style multi-select top bar, bottom action bar (Share / Load to Slot / Save / More),
// and floating 3-dot overflow submenu (Delete / Move to Category).

import { safeAreaInsets, Text, token, View } from "nsh";
import { Card, Divider, Icon, IconButton, M3 } from "nsh-m3";
import {
  CLOSE,
  DELETE,
  DOWNLOAD,
  DRIVE_FOLDER_UPLOAD,
  FOLDER,
  MORE_VERT,
  SHARE,
  STAR,
} from "nsh-m3/icons/outlined";
import { langSignal } from "../../grid/engine";
import { photos } from "../../grid/photos";
import { strings } from "../../i18n";
import {
  deleteSelectedStickers,
  exitSelectionMode,
  favoriteSelectedStickers,
  loadSelectedStickersToSlot,
  moveSelectedStickersToCategory,
  saveSelectedStickersToAlbum,
  selectAllIndices,
  selectAllInRange,
  selectedCount,
  selectionBusySignal,
  selectionModeSignal,
  selectionMoreOpenSignal,
  shareSelectedStickers,
} from "../../library/selection";
import { activeTabSignal, categoryDetailSignal } from "../state";

/** Compact selection header bar shown at the top while in multi-select mode. */
export function SelectionTopBar() {
  const s = () => strings(langSignal());
  const handleSelectAll = () => {
    const detail = activeTabSignal() === "categories" ? categoryDetailSignal() : null;
    if (detail) {
      if (detail.customIndices) {
        selectAllIndices(detail.customIndices);
      } else {
        selectAllInRange(detail.startIndex, detail.count);
      }
    } else {
      selectAllInRange(0, photos.length);
    }
  };

  return (
    <If when={selectionModeSignal()}>
      <View
        testID="selection-top-bar"
        style={{
          flexDirection: "row",
          alignItems: "center",
          justifyContent: "space-between",
          height: 56,
          paddingLeft: 8,
          paddingRight: 12,
          backgroundColor: token("m3-surface-container-low"),
        }}
      >
        <View style={{ flexDirection: "row", alignItems: "center", gap: 6 }}>
          <IconButton
            testID="selection-exit-btn"
            variant="text"
            size="small"
            accessibilityLabel={s().selExit}
            onPress={() => exitSelectionMode()}
          >
            <Icon source={CLOSE} size={22} />
          </IconButton>
          <Text
            style={{
              ...M3.typography("titleMedium"),
              color: token("m3-on-surface"),
              fontVariant: ["tabular-nums"],
            }}
          >
            {s().selCount(selectedCount())}
          </Text>
        </View>
        <View
          testID="selection-select-all-btn"
          accessibilityLabel={s().selSelectAll}
          onPress={handleSelectAll}
          style={{
            paddingTop: 6,
            paddingBottom: 6,
            paddingLeft: 12,
            paddingRight: 12,
            borderRadius: 999,
            backgroundColor: token("m3-secondary-container"),
          }}
        >
          <Text
            style={{
              ...M3.typography("labelLarge"),
              color: token("m3-on-secondary-container"),
            }}
          >
            {s().selSelectAll}
          </Text>
        </View>
      </View>
    </If>
  );
}

interface ActionItemProps {
  testID: string;
  icon: typeof SHARE;
  label?: string;
  accessibilityLabel: string;
  disabled?: boolean;
  onPress: () => void;
}

function BottomActionButton(props: ActionItemProps) {
  return (
    <View
      testID={props.testID}
      accessibilityLabel={props.accessibilityLabel}
      onPress={() => {
        if (!props.disabled) props.onPress();
      }}
      style={{
        flex: 1,
        alignItems: "center",
        justifyContent: "center",
        paddingTop: 10,
        paddingBottom: 10,
        gap: 4,
        opacity: props.disabled ? 0.45 : 1,
      }}
    >
      <Icon source={props.icon} size={22} color="onSurface" />
      <If when={Boolean(props.label)}>
        <Text
          style={{
            ...M3.typography("labelMedium"),
            color: token("m3-on-surface"),
          }}
        >
          {props.label ?? ""}
        </Text>
      </If>
    </View>
  );
}

/**
 * Gallery-style multi-select bottom action bar replacing the main bottom navigation tabs:
 * 1. 分享 (Share)
 * 2. 装填 (Load into slot)
 * 3. 保存 (Save to gallery)
 * 4. 三个点图标 (More -> popup submenu with 移动到分类 & 删除)
 */
export function SelectionBottomBar() {
  const insets = safeAreaInsets();
  const s = () => strings(langSignal());
  const disabled = () => selectionBusySignal() || selectedCount() === 0;

  return (
    <View
      testID="selection-bottom-bar"
      style={{
        backgroundColor: token("m3-surface-container"),
        borderTopWidth: 1,
        borderTopColor: token("m3-outline-variant"),
        paddingBottom: insets().bottom,
        paddingLeft: 8,
        paddingRight: 8,
      }}
    >
      <View
        style={{
          flexDirection: "row",
          alignItems: "center",
          justifyContent: "space-around",
          minHeight: 64,
        }}
      >
        <BottomActionButton
          testID="selection-action-share"
          icon={SHARE}
          label={s().selShare}
          accessibilityLabel={s().selShare}
          disabled={disabled()}
          onPress={() => void shareSelectedStickers()}
        />
        <BottomActionButton
          testID="selection-action-slot"
          icon={DRIVE_FOLDER_UPLOAD}
          label={s().selLoadSlot}
          accessibilityLabel={s().selLoadSlot}
          disabled={disabled()}
          onPress={() => void loadSelectedStickersToSlot()}
        />
        <BottomActionButton
          testID="selection-action-favorite"
          icon={STAR}
          label={s().selFavorite}
          accessibilityLabel={s().selFavorite}
          disabled={disabled()}
          onPress={() => void favoriteSelectedStickers()}
        />
        <BottomActionButton
          testID="selection-action-save"
          icon={DOWNLOAD}
          label={s().selSave}
          accessibilityLabel={s().selSave}
          disabled={disabled()}
          onPress={() => void saveSelectedStickersToAlbum()}
        />
        <BottomActionButton
          testID="selection-action-more"
          icon={MORE_VERT}
          accessibilityLabel={s().selMore}
          disabled={disabled()}
          onPress={() => selectionMoreOpenSignal.set(!selectionMoreOpenSignal())}
        />
      </View>
    </View>
  );
}

/** Floating 3-dot overflow submenu anchored above the bottom-right of `SelectionBottomBar`. */
export function SelectionMoreMenuOverlay() {
  const insets = safeAreaInsets();
  const s = () => strings(langSignal());

  return (
    <If when={selectionModeSignal() && selectionMoreOpenSignal()}>
      <View
        testID="selection-more-backdrop"
        style={{
          position: "absolute",
          left: 0,
          top: 0,
          right: 0,
          bottom: 0,
          zIndex: 50,
        }}
      >
        {/* Tap outside to dismiss */}
        <View
          accessibilityLabel={s().selMore}
          onPress={() => selectionMoreOpenSignal.set(false)}
          style={{
            position: "absolute",
            left: 0,
            top: 0,
            right: 0,
            bottom: 0,
            backgroundColor: "transparent",
          }}
        />
        <View
          style={{
            position: "absolute",
            right: 14,
            bottom: 74 + insets().bottom,
            minWidth: 184,
          }}
        >
          <Card
            testID="selection-more-menu"
            variant="elevated"
            shape="large"
            elevation="level3"
            containerColor="surfaceContainerHigh"
            style={{
              overflow: "hidden",
              paddingTop: 6,
              paddingBottom: 6,
            }}
          >
            <View
              testID="selection-more-move"
              accessibilityLabel={s().selMoveToCategory}
              onPress={() => moveSelectedStickersToCategory()}
              style={{
                flexDirection: "row",
                alignItems: "center",
                gap: 12,
                paddingTop: 12,
                paddingBottom: 12,
                paddingLeft: 16,
                paddingRight: 18,
              }}
            >
              <Icon source={FOLDER} size={20} color="onSurfaceVariant" />
              <Text
                style={{
                  ...M3.typography("bodyLarge"),
                  color: token("m3-on-surface"),
                }}
              >
                {s().selMoveToCategory}
              </Text>
            </View>
            <Divider />
            <View
              testID="selection-more-delete"
              accessibilityLabel={s().selDelete}
              onPress={() => void deleteSelectedStickers()}
              style={{
                flexDirection: "row",
                alignItems: "center",
                gap: 12,
                paddingTop: 12,
                paddingBottom: 12,
                paddingLeft: 16,
                paddingRight: 18,
              }}
            >
              <Icon source={DELETE} size={20} color="error" />
              <Text
                style={{
                  ...M3.typography("bodyLarge"),
                  color: token("m3-error"),
                }}
              >
                {s().selDelete}
              </Text>
            </View>
          </Card>
        </View>
      </View>
    </If>
  );
}
