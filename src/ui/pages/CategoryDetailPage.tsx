// Standalone category detail sub-page reusing Home's exact photo grid engine
// (`createGridEngine` + `Grid`) scoped strictly to the selected category's slice.

import { cleanup, effect, Text, token, View } from "nsh";
import { AppBar, Card, Divider, Icon, IconButton, M3, Shape, ThemeToggleButton } from "nsh-m3";
import { ARROW_BACK, PHOTO_LIBRARY } from "nsh-m3/icons/outlined";
import { clamp } from "../../grid/constants";
import { createGridEngine, langSignal, viewerSignal } from "../../grid/engine";
import { Grid } from "../../grid/Grid";
import { photos, wallCountSignal } from "../../grid/photos";
import { strings } from "../../i18n";
import { libraryRevisionSignal, type ImportTargetCategory } from "../../library/store";
import { ImportFabMenu } from "../components/ImportDialogs";
import {
  activeTabSignal,
  categoryDetailSignal,
  closeCategoryDetail,
  type CategoryDetailTarget,
} from "../state";

export function CategoryDetailPage(props: { target: CategoryDetailTarget }) {
  const currentTarget = () => categoryDetailSignal() ?? props.target;

  const importTarget = (): ImportTargetCategory | undefined => {
    const id = currentTarget().id;
    if (!id.startsWith("album-")) return undefined;
    return { id: id.slice("album-".length) };
  };

  const computeSlice = () => {
    const t = currentTarget();
    const wallLimit = Math.max(photos.length, wallCountSignal());
    const s =
      t.count <= 0 || wallLimit <= 0
        ? 0
        : clamp(t.startIndex, 0, wallLimit - 1);
    const c =
      t.count <= 0 || wallLimit <= 0
        ? 0
        : Math.max(0, Math.min(t.count, wallLimit - s));
    return { start: s, total: c };
  };
  const initial = computeSlice();

  // Dedicated instance of Home's exact pinch-to-zoom grid engine, scoped to [start, start + total).
  const wall = createGridEngine({
    startIndex: initial.start,
    count: initial.total,
    initialIndex: 0,
    primary: false,
  });
  wall.start();
  let lastRevision = libraryRevisionSignal();
  effect(() => {
    const rev = libraryRevisionSignal();
    const next = computeSlice();
    if (
      next.start !== wall.state.startIndex
      || next.total !== wall.state.count
      || rev !== lastRevision
    ) {
      lastRevision = rev;
      wall.syncWallCount(next.total, undefined, next.start);
    }
  });
  cleanup(() => wall.dispose());

  const title = () =>
    langSignal() === "zh" ? currentTarget().titleZh : currentTarget().titleEn;

  return (
    <View style={{ flex: 1, flexDirection: "column", backgroundColor: token("m3-surface") }}>
      <AppBar
        testID="category-detail-appbar"
        variant="small"
        containerColor="surfaceContainerLow"
        title={title()}
        subtitle={strings(langSignal()).itemsCount(computeSlice().total)}
        navigation={
          <IconButton
            testID="category-detail-back"
            variant="text"
            size="small"
            accessibilityLabel={strings(langSignal()).backToCategories}
            onPress={() => closeCategoryDetail()}
          >
            <Icon source={ARROW_BACK} size={22} />
          </IconButton>
        }
      >
        <ThemeToggleButton variant="text" size="small" />
      </AppBar>
      <Divider />

      {/* Exact same gesture surface & <Grid> component as Home's Viewport */}
      <View
        testID="category-detail-grid"
        ref={wall.attachMeasure}
        style={{
          flex: 1,
          minWidth: 0,
          minHeight: 0,
          position: "relative",
          overflow: "hidden",
          backgroundColor: token("m3-surface"),
        }}
        onLayout={(e) => {
          wall.setViewport(e.bounds.size.width, e.bounds.size.height);
          wall.measureNow();
        }}
        onStartShouldSetResponder={() => true}
        onResponderGrant={() => true}
        onResponderTerminationRequest={() => false}
        onTouchStart={wall.touchStart}
        onTouchMove={wall.touchMove}
        onTouchEnd={wall.touchEnd}
        onTouchCancel={wall.touchCancel}
        onWheel={wall.onWheel}
        onPinch={wall.onPinch}
        role="image"
        accessibilityLabel={strings(langSignal()).viewport}
      >
        <Grid
          frame={wall.frameSignal}
          offset={computeSlice().start}
          active={() => activeTabSignal() === "categories" && viewerSignal() === null}
        />

        <If when={computeSlice().total === 0}>
          <View
            style={{
              position: "absolute",
              left: 0,
              top: 0,
              right: 0,
              bottom: 0,
              alignItems: "center",
              justifyContent: "center",
              pointerEvents: "none",
            }}
          >
            <Card
              variant="filled"
              shape="extraLarge"
              containerColor="surfaceContainerLow"
              style={{ padding: 24, alignItems: "center", gap: 12 }}
            >
              <Shape
                shape="softBurst"
                size={64}
                containerColor="secondaryContainer"
                contentColor="onSecondaryContainer"
              >
                <Icon source={PHOTO_LIBRARY} size={28} />
              </Shape>
              <Text
                style={{
                  ...M3.typography("titleSmall"),
                  color: token("m3-on-surface-variant"),
                }}
              >
                {strings(langSignal()).empty}
              </Text>
            </Card>
          </View>
        </If>

        {/* Subtle density indicator synced to the engine's live column level */}
        <View
          style={{
            position: "absolute",
            left: 16,
            bottom: 16,
            borderRadius: 999,
            backgroundColor: token("m3-surface-container-high"),
            paddingTop: 4,
            paddingBottom: 4,
            paddingLeft: 10,
            paddingRight: 10,
            pointerEvents: "none",
          }}
        >
          <Text
            style={{
              ...M3.typography("labelSmall"),
              color: token("m3-on-surface-variant"),
              fontVariant: ["tabular-nums"],
            }}
          >
            {strings(langSignal()).density(wall.hudSignal().columns)}
          </Text>
        </View>

        <If when={importTarget() !== undefined}>
          <ImportFabMenu
            targetCategory={importTarget}
            fabTestID="category-detail-fab"
            itemTestIDPrefix="category-detail-fab-menu-"
          />
        </If>
      </View>
    </View>
  );
}
