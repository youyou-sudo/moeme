// Material 3 Expressive password dialog for encrypted ZIP / 7z / RAR archives
// and non-blocking import progress / completion status pill.

import { signal, Text, token, View } from "nsh";
import { Button, Card, Dialog, FabMenu, FabMenuItem, Icon, IconButton, M3, TextField } from "nsh-m3";
import {
  ADD_PHOTO_ALTERNATE,
  CHECK,
  CLOSE,
  DRIVE_FOLDER_UPLOAD,
  FOLDER_ZIP,
  LOCK,
  PHOTO_LIBRARY,
  VISIBILITY,
  VISIBILITY_OFF,
} from "nsh-m3/icons/outlined";
import { langSignal } from "../../grid/engine";
import { strings } from "../../i18n";
import {
  archivePasswordPromptSignal,
  cancelArchivePassword,
  dismissImportToast,
  importBusySignal,
  importToastSignal,
  runImportArchive,
  runImportFolder,
  runImportImages,
  setArchivePasswordDraft,
  submitArchivePassword,
  type ImportTargetCategory,
} from "../../library/store";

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
