// The Material 3 Expressive photo detail layer: AppBar header, elevated photo card,
// and floating bottom navigation Toolbar. Sits over the wall without touching its state.

import { cleanup, Image, safeAreaInsets, Text, token, View } from "nsh";
import { AppBar, Card, Icon, IconButton, M3, Toolbar } from "nsh-m3";
import { ARROW_BACK, BROKEN_IMAGE, CHEVRON_LEFT, CHEVRON_RIGHT } from "nsh-m3/icons/outlined";
import { engine, langSignal, viewerRangeSignal, viewerSignal } from "../../grid/engine";
import { placeholderFor, srcFor } from "../../grid/Grid";
import {
  formatDate,
  hasFailedTier,
  importedMetaForRecord,
  photos,
  releaseSourceTier,
  requestTierNow,
  resolveReadyTier,
  retainSourceTier,
  TIER_ORIG,
  TIER_XS,
  tierReadySignal,
  wallCountSignal,
} from "../../grid/photos";
import { strings } from "../../i18n";
import { chromeMs } from "../../motion/transitions";

/** The largest box the photo may use: the wall minus its M3 chrome and safe-area insets. */
function viewerBox(insetTop = 0, insetBottom = 0): { w: number; h: number } {
  return {
    w: Math.max(120, engine.state.W - 32),
    h: Math.max(160, engine.state.H - 236 - insetTop - insetBottom),
  };
}

/** One photo at its sharpest ready tier, keeping that tier retained while shown.
 * Every read of `props.index` is strictly reactive so stepping `<` / `>` updates dimensions and src. */
function ViewerPhoto(props: { index: number; insetTop: number; insetBottom: number }) {
  let heldSource = -1;
  let heldTier = -1;
  cleanup(() => {
    if (heldSource >= 0) releaseSourceTier(heldSource, heldTier);
  });

  const isFailed = () => {
    tierReadySignal();
    const photo = photos[props.index];
    return photo !== undefined && hasFailedTier(photo.sourceId, TIER_XS);
  };

  /** Binds the sharpest ready tier and keeps its sourceId retained across index changes. */
  function bindTier(): number {
    tierReadySignal();
    const idx = props.index;
    const photo = photos[idx];
    const srcId = photo !== undefined ? photo.sourceId : -1;
    const ready = resolveReadyTier(idx, TIER_ORIG, true);
    if (srcId !== heldSource || ready !== heldTier) {
      if (heldSource >= 0) releaseSourceTier(heldSource, heldTier);
      retainSourceTier(srcId, ready);
      heldSource = srcId;
      heldTier = ready;
    }
    return ready;
  }

  function computeImageStyle() {
    tierReadySignal();
    const idx = props.index;
    const photo = photos[idx];
    const meta = importedMetaForRecord(idx);
    const box = viewerBox(props.insetTop, props.insetBottom);
    if (!photo) {
      return { width: 0, height: 0 };
    }
    const realRatio =
      meta && meta.width > 0 && meta.height > 0
        ? meta.height / meta.width
        : photo.ratio;
    const height = Math.min(box.h, Math.max(96, box.w * realRatio));
    return {
      width: box.w,
      height,
      objectFit: (meta ? "contain" : "cover") as "contain" | "cover",
      objectPosition: "50% 50%",
    };
  }

  return (
    <View>
      <If when={isFailed()}>
        <Card
          variant="outlined"
          shape="extraLarge"
          containerColor="errorContainer"
          style={{ padding: 24, alignItems: "center", justifyContent: "center", gap: 10 }}
        >
          <Icon source={BROKEN_IMAGE} size={28} color="onErrorContainer" />
          <Text
            style={{
              ...M3.typography("bodyMedium"),
              color: token("m3-on-error-container"),
            }}
          >
            {strings(langSignal()).imageFailed}
          </Text>
        </Card>
      </If>
      <If when={!isFailed()}>
        <Card
          variant="elevated"
          shape="large"
          elevation="level2"
          containerColor="surfaceContainerLowest"
          style={{ overflow: "hidden" }}
        >
          <Image
            src={srcFor(props.index, bindTier())}
            placeholder={placeholderFor(props.index)}
            fadeDuration={0}
            style={computeImageStyle()}
          />
        </Card>
      </If>
    </View>
  );
}

function ViewerBody(props: { index: number }) {
  const insets = safeAreaInsets();
  const meta = () => {
    tierReadySignal();
    return importedMetaForRecord(props.index);
  };
  const titleText = () => {
    const m = meta();
    return m ? m.title : formatDate(props.index, langSignal());
  };
  const subtitleText = () => {
    const m = meta();
    if (!m) return undefined;
    const cat = m.categoryName || strings(langSignal()).uncategorizedAlbum;
    return `${cat} · ${m.width}×${m.height}`;
  };
  const activeBounds = () => {
    const totalWall = Math.max(photos.length, wallCountSignal());
    const r = viewerRangeSignal();
    if (r.count > 0 && props.index >= r.start && props.index < r.start + r.count) {
      const safeEnd = Math.min(totalWall, r.start + r.count);
      return { start: r.start, end: Math.max(r.start, safeEnd) };
    }
    return { start: 0, end: totalWall };
  };
  const stepTo = (nextGlobalIndex: number) => {
    const b = activeBounds();
    if (nextGlobalIndex < b.start || nextGlobalIndex >= b.end) return;
    requestTierNow(nextGlobalIndex, TIER_ORIG);
    viewerSignal.set(nextGlobalIndex);
  };

  return (
    <View
      // Claim the touches: the wall underneath must not zoom or scroll while open.
      onStartShouldSetResponder={() => true}
      onResponderTerminationRequest={() => false}
      accessibilityLabel={strings(langSignal()).viewer}
      style={{
        position: "absolute",
        left: 0,
        top: 0,
        right: 0,
        bottom: 0,
        backgroundColor: token("m3-surface"),
        transitionProperty: "opacity",
        transitionDuration: chromeMs(160),
      }}
    >
      <View
        style={{
          backgroundColor: token("m3-surface-container-low"),
          paddingTop: insets().top,
          paddingLeft: insets().left,
          paddingRight: insets().right,
        }}
      >
        <AppBar
          variant="small"
          containerColor="surfaceContainerLow"
          title={titleText()}
          subtitle={subtitleText()}
          navigation={
            <IconButton
              variant="tonal"
              size="small"
              accessibilityLabel={strings(langSignal()).back}
              onPress={() => engine.closeViewer()}
            >
              <Icon source={ARROW_BACK} size={20} />
            </IconButton>
          }
        />
      </View>
      <View style={{ flex: 1, alignItems: "center", justifyContent: "center", padding: 16 }}>
        <ViewerPhoto
          index={props.index}
          insetTop={insets().top}
          insetBottom={insets().bottom}
        />
      </View>
      <If when={meta() !== undefined}>
        <View
          testID="viewer-media-badges"
          style={{
            flexDirection: "row",
            alignItems: "center",
            justifyContent: "center",
            gap: 8,
            paddingBottom: 10,
            paddingLeft: 16,
            paddingRight: 16,
          }}
        >
          <View
            style={{
              borderRadius: 999,
              backgroundColor: token("m3-secondary-container"),
              paddingTop: 4,
              paddingBottom: 4,
              paddingLeft: 10,
              paddingRight: 10,
            }}
          >
            <Text
              style={{
                ...M3.typography("labelSmall"),
                color: token("m3-on-secondary-container"),
              }}
            >
              {strings(langSignal()).viewerWebpMultiTier}
            </Text>
          </View>
          <If when={Boolean(meta()?.gifPath)}>
            <View
              testID="viewer-gif-companion-badge"
              style={{
                borderRadius: 999,
                backgroundColor: token("m3-tertiary-container"),
                paddingTop: 4,
                paddingBottom: 4,
                paddingLeft: 10,
                paddingRight: 10,
              }}
            >
              <Text
                style={{
                  ...M3.typography("labelSmall"),
                  color: token("m3-on-tertiary-container"),
                }}
              >
                {strings(langSignal()).viewerOriginalAndGif(meta()?.fileExt ?? "")}
              </Text>
            </View>
          </If>
        </View>
      </If>
      <View style={{ alignItems: "center", paddingBottom: 20 + insets().bottom }}>
        <Toolbar variant="floating" color="standard" accessibilityLabel={strings(langSignal()).viewer}>
          <IconButton
            size="small"
            accessibilityLabel={langSignal() === "zh" ? "上一张照片" : "Previous photo"}
            disabled={props.index <= activeBounds().start}
            onPress={() => stepTo(props.index - 1)}
          >
            <Icon source={CHEVRON_LEFT} size={20} />
          </IconButton>
          <View style={{ paddingLeft: 10, paddingRight: 10 }}>
            <Text
              style={{
                ...M3.typography("labelLargeEmphasized"),
                color: token("m3-on-surface"),
                fontVariant: ["tabular-nums"],
              }}
            >
              {(() => {
                const b = activeBounds();
                return strings(langSignal()).photoOf(
                  props.index - b.start + 1,
                  Math.max(1, b.end - b.start),
                );
              })()}
            </Text>
          </View>
          <IconButton
            size="small"
            accessibilityLabel={langSignal() === "zh" ? "下一张照片" : "Next photo"}
            disabled={props.index + 1 >= activeBounds().end}
            onPress={() => stepTo(props.index + 1)}
          >
            <Icon source={CHEVRON_RIGHT} size={20} />
          </IconButton>
        </Toolbar>
      </View>
    </View>
  );
}

export function PhotoViewer() {
  return (
    <If when={viewerSignal() !== null}>
      <ViewerBody index={viewerSignal() ?? 0} />
    </If>
  );
}
