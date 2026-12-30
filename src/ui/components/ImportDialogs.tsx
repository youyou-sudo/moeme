// Material 3 Expressive password dialog for encrypted ZIP / 7z / RAR archives
// and non-blocking import progress / completion status pill.

import { cleanup, effect, Image, signal, Text, token, View } from "nsh";
import { BackHandler } from "nsh/mobile";
import {
  Button,
  Card,
  Dialog,
  FabMenu,
  FabMenuItem,
  Icon,
  IconButton,
  List,
  ListItem,
  M3,
  TextField,
} from "nsh-m3";
import {
  ADD_PHOTO_ALTERNATE,
  CHECK,
  CLOSE,
  CREATE_NEW_FOLDER,
  DRIVE_FOLDER_UPLOAD,
  FOLDER,
  FOLDER_ZIP,
  LOCK,
  PHOTO_LIBRARY,
  SEARCH,
  SELL,
  VISIBILITY,
  VISIBILITY_OFF,
} from "nsh-m3/icons/outlined";
import { langSignal } from "../../grid/engine";
import { strings } from "../../i18n";
import {
  archivePasswordPromptSignal,
  cancelArchivePassword,
  cancelImportCategoryPrompt,
  confirmImportCategoryPrompt,
  dismissImportToast,
  IMPORT_CATEGORY_CUSTOM_NEW_CHOICE,
  IMPORT_CATEGORY_DEFAULT_CHOICE,
  IMPORT_CATEGORY_FOLDER_NEW_CHOICE,
  importBusySignal,
  importCategoryPromptSignal,
  importToastSignal,
  runImportArchive,
  runImportFolder,
  runImportImages,
  selectImportCategoryChoice,
  setArchivePasswordDraft,
  setImportCustomCategoryName,
  submitArchivePassword,
  type ImportTargetCategory,
} from "../../library/store";
import { categoriesSignal, categoryLabel, categoryThumbSrc } from "../state";
import { DragScroll } from "./DragScroll";

export function ImportFabMenu(props: {
  open?: () => boolean;
  onOpenChange?: (open: boolean) => void;
  targetCategory?: () => ImportTargetCategory | undefined;
  fabTestID?: string;
  itemTestIDPrefix?: string;
}) {
  const localOpen = signal(false);
  const isOpen = () => (props.open ? props.open() : localOpen());
  const setOpen = (v: boolean) => {
    if (props.onOpenChange) {
      props.onOpenChange(v);
    } else {
      localOpen.set(v);
    }
  };
  const fabTestID = props.fabTestID ?? "moemo-fab";
  const prefix = props.itemTestIDPrefix ?? "fab-menu-";

  const offBack = BackHandler.on("press", () => {
    if (isOpen()) {
      setOpen(false);
      return true;
    }
    return false;
  });
  cleanup(offBack);

  return (
    <>
      {/* Tap-outside scrim to close expanded FAB menu */}
      <If when={isOpen()}>
        <View
          style={{
            position: "absolute",
            left: 0,
            top: 0,
            right: 0,
            bottom: 0,
          }}
          onPress={() => setOpen(false)}
        />
      </If>

      {/* Bottom-right Material 3 Expressive FAB Menu */}
      <View
        style={{
          position: "absolute",
          right: 16,
          bottom: 16,
          pointerEvents: "box-none",
        }}
      >
        <FabMenu
          testID={fabTestID}
          open={isOpen()}
          variant="primary"
          accessibilityLabel={strings(langSignal()).addSticker}
          onToggle={(e) => setOpen(e.open)}
        >
          <FabMenuItem
            testID={prefix + "import-images"}
            label={strings(langSignal()).importImages}
            icon={<Icon source={ADD_PHOTO_ALTERNATE} size={20} />}
            onPress={() => {
              setOpen(false);
              void runImportImages(props.targetCategory?.());
            }}
          />
          <FabMenuItem
            testID={prefix + "import-folder"}
            label={strings(langSignal()).importFolder}
            icon={<Icon source={DRIVE_FOLDER_UPLOAD} size={20} />}
            onPress={() => {
              setOpen(false);
              void runImportFolder(props.targetCategory?.());
            }}
          />
          <FabMenuItem
            testID={prefix + "import-archive"}
            label={strings(langSignal()).importArchive}
            icon={<Icon source={FOLDER_ZIP} size={20} />}
            onPress={() => {
              setOpen(false);
              void runImportArchive(props.targetCategory?.());
            }}
          />
        </FabMenu>
      </View>
      <ImportStatusBanner />
    </>
  );
}

export function ImportStatusBanner() {
  const busy = () => importBusySignal();
  const toast = () => importToastSignal();

  return (
    <If when={busy() || toast() !== null}>
      <View
        style={{
          position: "absolute",
          left: 16,
          right: 88,
          bottom: 20,
          alignItems: "flex-start",
          pointerEvents: "box-none",
        }}
      >
        <Card
          testID="import-status-banner"
          variant="elevated"
          shape="large"
          elevation="level3"
          containerColor={
            !busy() && toast()?.kind === "error"
              ? "errorContainer"
              : "secondaryContainer"
          }
          style={{
            maxWidth: 340,
            paddingTop: 10,
            paddingBottom: 10,
            paddingLeft: 14,
            paddingRight: 12,
          }}
        >
          <View
            style={{
              flexDirection: "row",
              alignItems: "center",
              gap: 10,
            }}
          >
            <Icon
              source={busy() ? PHOTO_LIBRARY : toast()?.kind === "error" ? CLOSE : CHECK}
              size={18}
              color={
                !busy() && toast()?.kind === "error"
                  ? "onErrorContainer"
                  : "onSecondaryContainer"
              }
            />
            <Text
              testID="import-status-text"
              style={{
                ...M3.typography("labelLarge"),
                flexShrink: 1,
                color:
                  !busy() && toast()?.kind === "error"
                    ? token("m3-on-error-container")
                    : token("m3-on-secondary-container"),
              }}
            >
              {busy() ? strings(langSignal()).importingBusy : (toast()?.message ?? "")}
            </Text>
            <If when={!busy() && toast() !== null}>
              <IconButton
                testID="import-status-dismiss"
                variant="text"
                size="extraSmall"
                accessibilityLabel={strings(langSignal()).done}
                onPress={() => dismissImportToast()}
              >
                <Icon
                  source={CLOSE}
                  size={16}
                  color={
                    toast()?.kind === "error"
                      ? "onErrorContainer"
                      : "onSecondaryContainer"
                  }
                />
              </IconButton>
            </If>
          </View>
        </Card>
      </View>
    </If>
  );
}

export function ArchivePasswordDialog() {
  const showPassword = signal(false);
  const prompt = () => archivePasswordPromptSignal();

  const offBack = BackHandler.on("press", () => {
    if (prompt() !== null) {
      if (!prompt()?.submitting) {
        showPassword.set(false);
        cancelArchivePassword();
      }
      return true;
    }
    return false;
  });
  cleanup(offBack);

  return (
    <Dialog
      testID="archive-password-dialog"
      open={prompt() !== null}
      title={strings(langSignal()).archivePasswordTitle}
      icon={<Icon source={FOLDER_ZIP} size={24} color="primary" />}
      onDismiss={() => {
        if (!prompt()?.submitting) {
          showPassword.set(false);
          cancelArchivePassword();
        }
      }}
      actions={
        <View style={{ flexDirection: "row", gap: 8 }}>
          <Button
            testID="archive-password-cancel"
            variant="text"
            size="small"
            disabled={Boolean(prompt()?.submitting)}
            onPress={() => {
              showPassword.set(false);
              cancelArchivePassword();
            }}
          >
            <Text style={M3.typography("labelLarge")}>
              {strings(langSignal()).archivePasswordCancel}
            </Text>
          </Button>
          <Button
            testID="archive-password-submit"
            variant="filled"
            size="small"
            disabled={Boolean(prompt()?.submitting) || !(prompt()?.password.length)}
            onPress={() => void submitArchivePassword()}
          >
            <Text style={M3.typography("labelLarge")}>
              {strings(langSignal()).archivePasswordSubmit}
            </Text>
          </Button>
        </View>
      }
    >
      <View style={{ gap: 14, width: "100%" }}>
        <Text
          style={{
            ...M3.typography("bodyMedium"),
            color: token("m3-on-surface-variant"),
          }}
        >
          {strings(langSignal()).archivePasswordDesc(prompt()?.archiveName ?? "")}
        </Text>
        <TextField
          testID="archive-password-input"
          variant="outlined"
          label={strings(langSignal()).archivePasswordLabel}
          placeholder={strings(langSignal()).archivePasswordPlaceholder}
          value={prompt()?.password ?? ""}
          masked={!showPassword()}
          autoCapitalize="none"
          autoCorrect={false}
          returnKeyType="done"
          disabled={Boolean(prompt()?.submitting)}
          error={Boolean(prompt()?.errorText)}
          errorText={prompt()?.errorText ?? null}
          leadingIcon={<Icon source={LOCK} size={18} color="onSurfaceVariant" />}
          trailingIcon={
            <IconButton
              testID="archive-password-toggle-mask"
              variant="text"
              size="extraSmall"
              accessibilityLabel={strings(langSignal()).archivePasswordLabel}
              onPress={() => showPassword.set(!showPassword())}
            >
              <Icon
                source={showPassword() ? VISIBILITY_OFF : VISIBILITY}
                size={18}
                color="onSurfaceVariant"
              />
            </IconButton>
          }
          onChange={(e) => setArchivePasswordDraft(e.value)}
          onSubmit={() => void submitArchivePassword()}
        />
      </View>
    </Dialog>
  );
}

export function ImportCategoryDialog() {
  const prompt = () => importCategoryPromptSignal();
  const searchQuery = signal("");
  let lastPromptId: string | null = null;

  effect(() => {
    const pid = prompt()?.pendingId ?? null;
    if (pid !== lastPromptId) {
      lastPromptId = pid;
      searchQuery.set("");
    }
  });

  const offBack = BackHandler.on("press", () => {
    if (prompt() !== null) {
      if (!prompt()?.submitting) {
        cancelImportCategoryPrompt();
      }
      return true;
    }
    return false;
  });
  cleanup(offBack);

  const existingCategories = () =>
    categoriesSignal().filter(
      (c): c is typeof c & { id: string } =>
        typeof c.id === "string" && c.id !== IMPORT_CATEGORY_DEFAULT_CHOICE,
    );

  const defaultCategoryThumb = () => {
    const uncat = categoriesSignal().find((c) => c.id === IMPORT_CATEGORY_DEFAULT_CHOICE);
    return uncat ? (categoryThumbSrc(uncat) ?? null) : null;
  };

  const optionItems = () => {
    const p = prompt();
    const s = strings(langSignal());
    const items: Array<{
      key: string;
      testID: string;
      headline: string;
      searchText: string;
      supportingText: string;
      thumbSrc: NonNullable<ReturnType<typeof categoryThumbSrc>> | null;
      fallbackIcon: typeof FOLDER;
      fallbackColor: "primary" | "onSurfaceVariant";
    }> = [];

    if (p?.kind === "folder" && !p.folderMatchesExisting) {
      items.push({
        key: IMPORT_CATEGORY_FOLDER_NEW_CHOICE,
        testID: "import-category-option-folder-new",
        headline: p.folderName,
        searchText: p.folderName.toLowerCase(),
        supportingText: s.importCategoryNewFromFolder,
        thumbSrc: null,
        fallbackIcon: CREATE_NEW_FOLDER,
        fallbackColor: "primary",
      });
    }

    items.push({
      key: IMPORT_CATEGORY_DEFAULT_CHOICE,
      testID: "import-category-option-default",
      headline: s.defaultCategory,
      searchText: `${s.defaultCategory} ${s.uncategorizedAlbum} 默认分类 未分类 default`.toLowerCase(),
      supportingText: s.importCategoryDefaultDesc,
      thumbSrc: defaultCategoryThumb(),
      fallbackIcon: PHOTO_LIBRARY,
      fallbackColor: "onSurfaceVariant",
    });

    for (const cat of existingCategories()) {
      const label = categoryLabel(cat, langSignal());
      items.push({
        key: cat.id,
        testID: "import-category-option-" + cat.id,
        headline: label,
        searchText: `${label} ${cat.labelZh} ${cat.labelEn}`.toLowerCase(),
        supportingText: s.itemsCount(cat.count),
        thumbSrc: categoryThumbSrc(cat) ?? null,
        fallbackIcon: FOLDER,
        fallbackColor: "onSurfaceVariant",
      });
    }

    const q = searchQuery().trim().toLowerCase();
    if (!q) return items;
    return items.filter((item) => item.searchText.includes(q));
  };

  const isCustomNewSelected = () =>
    prompt()?.selectedChoice === IMPORT_CATEGORY_CUSTOM_NEW_CHOICE;

  const customNameTrimmed = () => (prompt()?.customCategoryName ?? "").trim();

  const totalListCount = () => optionItems().length + 1;

  const handleSelectCreateNew = () => {
    selectImportCategoryChoice(IMPORT_CATEGORY_CUSTOM_NEW_CHOICE);
    const curName = (prompt()?.customCategoryName ?? "").trim();
    const q = searchQuery().trim();
    if (!curName && q) {
      setImportCustomCategoryName(q);
    }
  };

  const renderCategoryList = () => {
    const s = strings(langSignal());
    const customSelected = isCustomNewSelected();
    const typedName = customNameTrimmed();
    return (
      <List variant="segmented" style={{ width: "100%" }}>
        {optionItems().map((item) => {
          const selected = () => prompt()?.selectedChoice === item.key;
          return (
            <ListItem
              testID={item.testID}
              headline={item.headline}
              supportingText={item.supportingText}
              leading={
                <View
                  style={{
                    width: 44,
                    height: 44,
                    borderRadius: 12,
                    overflow: "hidden",
                    alignItems: "center",
                    justifyContent: "center",
                    backgroundColor: token("m3-surface-container-highest"),
                  }}
                >
                  {item.thumbSrc ? (
                    <Image
                      src={item.thumbSrc}
                      style={{ width: 44, height: 44, objectFit: "cover" }}
                    />
                  ) : (
                    <Icon source={item.fallbackIcon} size={20} color={item.fallbackColor} />
                  )}
                </View>
              }
              trailing={
                <If when={selected()}>
                  <Icon source={CHECK} size={20} color="primary" />
                </If>
              }
              selected={selected()}
              disabled={Boolean(prompt()?.submitting)}
              interactive
              onPress={() => selectImportCategoryChoice(item.key)}
            />
          );
        })}
        <ListItem
          testID="import-category-option-create-new"
          headline={customSelected && typedName ? typedName : s.importCategoryCreateNew}
          supportingText={
            customSelected && typedName
              ? s.importCategoryCreateNewSelectedDesc
              : s.importCategoryCreateNewDesc
          }
          leading={
            <View
              style={{
                width: 44,
                height: 44,
                borderRadius: 12,
                overflow: "hidden",
                alignItems: "center",
                justifyContent: "center",
                backgroundColor: customSelected
                  ? token("m3-primary-container")
                  : token("m3-surface-container-highest"),
              }}
            >
              <Icon
                source={CREATE_NEW_FOLDER}
                size={20}
                color={customSelected ? "onPrimaryContainer" : "primary"}
              />
            </View>
          }
          trailing={
            <If when={customSelected}>
              <Icon source={CHECK} size={20} color="primary" />
            </If>
          }
          selected={customSelected}
          disabled={Boolean(prompt()?.submitting)}
          interactive
          onPress={handleSelectCreateNew}
        />
      </List>
    );
  };

  return (
    <Dialog
      testID="import-category-dialog"
      open={prompt() !== null}
      title={strings(langSignal()).importCategoryTitle}
      icon={<Icon source={SELL} size={24} color="primary" />}
      onDismiss={() => {
        if (!prompt()?.submitting) {
          cancelImportCategoryPrompt();
        }
      }}
      actions={
        <View style={{ flexDirection: "row", gap: 8 }}>
          <Button
            testID="import-category-cancel"
            variant="text"
            size="small"
            disabled={Boolean(prompt()?.submitting)}
            onPress={() => cancelImportCategoryPrompt()}
          >
            <Text style={M3.typography("labelLarge")}>
              {strings(langSignal()).importCategoryCancel}
            </Text>
          </Button>
          <Button
            testID="import-category-confirm"
            variant="filled"
            size="small"
            disabled={
              Boolean(prompt()?.submitting) ||
              (isCustomNewSelected() && customNameTrimmed().length === 0)
            }
            onPress={() => void confirmImportCategoryPrompt()}
          >
            <Text style={M3.typography("labelLarge")}>
              {strings(langSignal()).importCategoryConfirm}
            </Text>
          </Button>
        </View>
      }
    >
      <View style={{ gap: 12, width: "100%" }}>
        <Text
          style={{
            ...M3.typography("bodyMedium"),
            color: token("m3-on-surface-variant"),
          }}
        >
          {(() => {
            const p = prompt();
            const s = strings(langSignal());
            if (!p) return "";
            return p.kind === "folder"
              ? s.importCategoryFolderDesc(p.folderName)
              : s.importCategoryImagesDesc(p.count);
          })()}
        </Text>

        <TextField
          testID="import-category-search"
          variant="outlined"
          placeholder={strings(langSignal()).importCategorySearchPlaceholder}
          value={searchQuery()}
          autoCapitalize="none"
          autoCorrect={false}
          disabled={Boolean(prompt()?.submitting)}
          leadingIcon={<Icon source={SEARCH} size={18} color="onSurfaceVariant" />}
          trailingIcon={
            searchQuery().length > 0 ? (
              <IconButton
                testID="import-category-search-clear"
                variant="text"
                size="extraSmall"
                accessibilityLabel={strings(langSignal()).importCategoryCancel}
                onPress={() => searchQuery.set("")}
              >
                <Icon source={CLOSE} size={16} color="onSurfaceVariant" />
              </IconButton>
            ) : undefined
          }
          onChange={(e) => searchQuery.set(e.value)}
        />

        <View
          style={{
            width: "100%",
            borderRadius: 20,
            overflow: "hidden",
            backgroundColor: token("m3-surface-container-low"),
          }}
        >
          <If when={optionItems().length === 0}>
            <View style={{ paddingTop: 14, paddingBottom: 6, paddingHorizontal: 16, alignItems: "center", justifyContent: "center" }}>
              <Text
                style={{
                  ...M3.typography("bodySmall"),
                  color: token("m3-on-surface-variant"),
                }}
              >
                {strings(langSignal()).importCategoryNoMatch}
              </Text>
            </View>
          </If>
          <If when={totalListCount() > 4}>
            <DragScroll
              testID="import-category-scroll"
              style={{ height: isCustomNewSelected() ? 220 : 280, width: "100%" }}
              contentStyle={{ padding: 6 }}
              fadeColorToken="m3-surface-container-low"
              fadeSize={32}
            >
              {renderCategoryList()}
            </DragScroll>
          </If>
          <If when={totalListCount() <= 4}>
            <View style={{ width: "100%", padding: 6 }}>
              {renderCategoryList()}
            </View>
          </If>
        </View>

        <If when={isCustomNewSelected()}>
          <TextField
            testID="import-category-new-name-input"
            variant="outlined"
            label={strings(langSignal()).importCategoryNewNameLabel}
            placeholder={strings(langSignal()).importCategoryNewNamePlaceholder}
            value={prompt()?.customCategoryName ?? ""}
            autoCapitalize="none"
            autoCorrect={false}
            returnKeyType="done"
            disabled={Boolean(prompt()?.submitting)}
            leadingIcon={<Icon source={CREATE_NEW_FOLDER} size={18} color="primary" />}
            trailingIcon={
              (prompt()?.customCategoryName ?? "").length > 0 ? (
                <IconButton
                  testID="import-category-new-name-clear"
                  variant="text"
                  size="extraSmall"
                  accessibilityLabel={strings(langSignal()).importCategoryCancel}
                  onPress={() => setImportCustomCategoryName("")}
                >
                  <Icon source={CLOSE} size={16} color="onSurfaceVariant" />
                </IconButton>
              ) : undefined
            }
            onChange={(e) => setImportCustomCategoryName(e.value)}
            onSubmit={() => {
              if (customNameTrimmed().length > 0) {
                void confirmImportCategoryPrompt();
              }
            }}
          />
        </If>
      </View>
    </Dialog>
  );
}
