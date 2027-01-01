// Material 3 Expressive 2-tier Home header:
// 1. AppBar ("moemo" + compact search pill + theme toggle)
// 2. Horizontal quick-access icons (Favorites, Recent, All) + scroll-synced category thumbnail strip
// Paired with M3 SearchView overlay.

import {
  cleanup,
  colorScheme,
  effect,
  host,
  Image,
  Scroll,
  signal,
  Text,
  token,
  View,
  type GestureResponderEvent,
  type JSX,
  type ResponderGestureState,
  type ScrollRef,
  type WheelEvent,
} from "nsh";
import {
  AppBar,
  Divider,
  Icon,
  IconButton,
  List,
  ListItem,
  M3,
  Menu,
  MenuItem,
  SearchView,
  ThemeToggleButton,
} from "nsh-m3";
import {
  ARROW_DROP_DOWN,
  CHECK,
  CHEVRON_RIGHT,
  CLOSE,
  FULLSCREEN,
  SCHEDULE,
  SEARCH,
  STAR,
} from "nsh-m3/icons/outlined";
import { DAY_SIZE } from "../../grid/constants";
import { engine, hudSignal, langSignal, primaryIndexMapSignal } from "../../grid/engine";
import { photos } from "../../grid/photos";
import {
  favoriteStickerIdsSignal,
  recentStickerIdsSignal,
  resolveStickerIndicesByIds,
} from "../../library/store";
import { strings } from "../../i18n";
import {
  type SlotSaveFormat,
} from "../../settings/store";
import {
  effectiveOverlayFormat,
  foregroundAppSignal,
  selectOverlayFormatWithHabit,
} from "../../rules/store";
import { selectionModeSignal } from "../../library/selection";
import { SelectionTopBar } from "./SelectionBar";
import {
  categoriesSignal,
  categoryLabel,
  categoryThumbSrc,
  effectiveSeedColor,
  importedTotalCountSignal,
  resolvedSelectionForRecord,
  schemeSignal,
  searchOpenSignal,
  searchQuerySignal,
  selectCategory,
  selectQuickView,
  syncQuickViewOnScroll,
} from "../state";

function SearchPill(props?: { fullWidth?: boolean }) {
  const fullWidth = props?.fullWidth === true;
  return (
    <View
      testID="home-search-pill"
      role="button"
      accessibilityLabel={strings(langSignal()).searchPlaceholder}
      onPress={() => searchOpenSignal.set(true)}
      style={{
        height: 34,
        ...(fullWidth
          ? { flex: 1, minWidth: 0, width: "100%" }
          : { minWidth: 112, maxWidth: 164 }),
        borderRadius: 999,
        backgroundColor: token("m3-surface-container-high"),
        paddingLeft: 12,
        paddingRight: 14,
        flexDirection: "row",
        alignItems: "center",
        gap: 6,
      }}
    >
      <Icon source={SEARCH} size={16} color="onSurfaceVariant" />
      <Text
        style={{
          ...M3.typography("bodyMedium"),
          color: searchQuerySignal()
            ? token("m3-on-surface")
            : token("m3-on-surface-variant"),
        }}
      >
        {searchQuerySignal() || strings(langSignal()).searchPlaceholder}
      </Text>
    </View>
  );
}

const STRIP_FADE_WIDTH = 32;
const STRIP_FADE_RAMP = 20;
const STRIP_DRAG_THRESHOLD = 5;
/** Higher touch drag threshold (dp) for the floating window bottom bar so slight finger movement on tap does not hijack clicks into scrolls. */
const BOTTOM_TOUCH_DRAG_THRESHOLD = 18;
function estimatedStripContentWidth(isBottom = false): number {
  const itemCount = 2 + categoriesSignal().length;
  const size = isBottom ? 30 : 40;
  const gap = isBottom ? 6 : 8;
  return 14 + 14 + itemCount * size + Math.max(0, itemCount - 1) * gap;
}

function headerSurfaceRgbTriple(): string {
  // Track colorScheme(), effectiveSeedColor(), and schemeSignal() so edge masks
  // recompute synchronously on light/dark, seed color, or scheme variant changes.
  const dark = colorScheme() === "dark";
  const palette = M3.theme({
    seed: effectiveSeedColor(),
    scheme: schemeSignal(),
  }).cssVars[dark ? "dark" : "light"];
  const hex = (palette["m3-surface-container-low"] ?? token("m3-surface-container-low")).trim();
  if (hex.startsWith("#") && (hex.length === 7 || hex.length === 9)) {
    const r = Number.parseInt(hex.slice(1, 3), 16);
    const g = Number.parseInt(hex.slice(3, 5), 16);
    const b = Number.parseInt(hex.slice(5, 7), 16);
    if (Number.isFinite(r) && Number.isFinite(g) && Number.isFinite(b)) {
      return `${r},${g},${b}`;
    }
  }
  return dark ? "29,27,32" : "247,242,250";
}

function stripFadeGradient(direction: "to right" | "to left"): string {
  const rgb = headerSurfaceRgbTriple();
  return `linear-gradient(${direction}, rgba(${rgb},1) 0%, rgba(${rgb},0.72) 38%, rgba(${rgb},0) 100%)`;
}

function activateQuickFilter(kind: "favorites" | "recent"): void {
  selectQuickView(kind, 0, 0);
  const ids = kind === "favorites" ? favoriteStickerIdsSignal() : recentStickerIdsSignal();
  const indices = resolveStickerIndicesByIds(ids);
  primaryIndexMapSignal.set(indices);
  engine.syncWallCount(indices.length, 0);
}

function activateCategoryJump(cat: {
  id: string | number;
  startIndex: number;
  count: number;
}): void {
  selectCategory(cat.id);
  if (primaryIndexMapSignal() !== undefined) {
    primaryIndexMapSignal.set(undefined);
    engine.syncWallCount(photos.length, cat.count > 0 ? cat.startIndex : 0);
  } else if (cat.count > 0) {
    engine.jumpToIndex(cat.startIndex);
  }
}

/** Horizontal quick-access controls + scroll-synced category thumbnail strip. */
export function CategoryStrip(props?: { position?: "top" | "bottom" }) {
  const isBottom = props?.position === "bottom";
  let stripRef: ScrollRef | null = null;
  let stripWidth = 0;
  let stripContentWidth = estimatedStripContentWidth(isBottom);
  let maxScrollVal = 0;

  const stripScrollX = signal(0);
  const stripMaxScrollX = signal(0);
  const isStripDragging = signal(false);

  // Drag-to-scroll state (desktop mouse on top/bottom, plus threshold-gated touch on overlay bottom bar).
  let currentStripX = 0;
  let lastSentStripPx = -1;
  let programmaticStripUntil = 0;
  let dragStartPageX = 0;
  let dragStartScrollX = 0;
  let dragSamples: Array<{ x: number; t: number }> = [];
  let suppressPressUntil = 0;
  let coastRaf = 0;

  const stopCoast = () => {
    if (coastRaf) {
      cancelAnimationFrame(coastRaf);
      coastRaf = 0;
    }
  };
  cleanup(() => stopCoast());

  const clampStripX = (x: number) => Math.max(0, Math.min(maxScrollVal, x));

  const syncStripBounds = (viewportW: number, contentW: number) => {
    stripWidth = viewportW;
    stripContentWidth = Math.max(contentW, estimatedStripContentWidth(isBottom));
    maxScrollVal = Math.max(0, stripContentWidth - stripWidth);
    stripMaxScrollX.set(maxScrollVal);
  };

  const applyStripScroll = (x: number, animated = false) => {
    const clamped = clampStripX(x);
    currentStripX = clamped;
    const rounded = Math.round(clamped);
    if (animated || rounded !== lastSentStripPx) {
      lastSentStripPx = rounded;
      programmaticStripUntil = Date.now() + 90;
      stripScrollX.set(clamped);
      stripRef?.scrollTo({ x: rounded, animated });
    }
  };

  const computeStripVelocity = (): number => {
    if (dragSamples.length < 2) return 0;
    const last = dragSamples[dragSamples.length - 1]!;
    if (Date.now() - last.t > 70) return 0;
    let first = dragSamples[0]!;
    for (let i = dragSamples.length - 2; i >= 0; i--) {
      const s = dragSamples[i]!;
      first = s;
      if (last.t - s.t >= 60) break;
    }
    const dtMs = last.t - first.t;
    if (dtMs < 8) return 0;
    return ((first.x - last.x) / dtMs) * 1000;
  };

  const startCoast = (initialVelocity: number) => {
    stopCoast();
    let v = Math.max(-2400, Math.min(2400, initialVelocity));
    let pos = currentStripX;
    let lastTs = 0;
    const step = (ts: number) => {
      if (!lastTs) {
        lastTs = ts;
        coastRaf = requestAnimationFrame(step);
        return;
      }
      const dt = Math.min(0.05, Math.max(0.001, (ts - lastTs) / 1000));
      lastTs = ts;
      const next = pos + v * dt;
      const clamped = clampStripX(next);
      pos = clamped;
      applyStripScroll(clamped, false);
      v *= Math.exp(-6.5 * dt);
      if (Math.abs(v) < 18 || clamped !== next) {
        coastRaf = 0;
        stripScrollX.set(currentStripX);
        return;
      }
      coastRaf = requestAnimationFrame(step);
    };
    coastRaf = requestAnimationFrame(step);
  };

  const liveSelection = () => resolvedSelectionForRecord(hudSignal().dateIndex);

  const leftFadeOpacity = () =>
    Math.min(1, Math.max(0, stripScrollX() / STRIP_FADE_RAMP));
  const rightFadeOpacity = () =>
    Math.min(1, Math.max(0, (stripMaxScrollX() - stripScrollX()) / STRIP_FADE_RAMP));

  // Release any Favorites/Recent pin as soon as the user scrolls away, and keep the
  // active category thumbnail scrolled into view in the horizontal strip.
  let lastScrolledActive: string | number | null = null;
  let lastScrolledListLen = -1;
  effect(() => {
    const dateIndex = hudSignal().dateIndex;
    const list = categoriesSignal();
    syncStripBounds(stripWidth, stripContentWidth);
    syncQuickViewOnScroll(dateIndex);

    const active = resolvedSelectionForRecord(dateIndex);
    if (!stripRef || stripWidth <= 0) return;
    if (active === lastScrolledActive && list.length === lastScrolledListLen) return;
    lastScrolledActive = active;
    lastScrolledListLen = list.length;
    stopCoast();
    if (active !== "favorites" && active !== "recent" && active !== "all") {
      const idx = Math.max(0, list.findIndex((c) => c.id === active));
      const step = isBottom ? 36 : 48;
      const itemCenter = 14 + 2 * step + idx * step + step / 2;
      const targetX = clampStripX(itemCenter - stripWidth / 2);
      applyStripScroll(targetX, true);
    } else {
      applyStripScroll(0, true);
    }
  });

  const handleStripMoveCapture = (
    e: GestureResponderEvent,
    g: ResponderGestureState,
  ) => {
    if (maxScrollVal <= 0.5) return false;
    if (e.pointerType === "mouse") {
      return Math.abs(g.dx) > STRIP_DRAG_THRESHOLD && Math.abs(g.dx) >= Math.abs(g.dy);
    }
    if (isBottom) {
      return (
        Math.abs(g.dx) > BOTTOM_TOUCH_DRAG_THRESHOLD
        && Math.abs(g.dx) >= Math.abs(g.dy) * 1.15
      );
    }
    return false;
  };

  const handleStripResponderGrant = (e: GestureResponderEvent) => {
    stopCoast();
    isStripDragging.set(true);
    dragStartPageX = e.pageX;
    dragStartScrollX = currentStripX;
    lastSentStripPx = Math.round(currentStripX);
    dragSamples = [{ x: e.pageX, t: Date.now() }];
    return true;
  };

  const handleStripResponderMove = (e: GestureResponderEvent) => {
    if (!isStripDragging()) return;
    const now = Date.now();
    dragSamples.push({ x: e.pageX, t: now });
    while (dragSamples.length > 8 && now - dragSamples[0]!.t > 120) {
      dragSamples.shift();
    }
    applyStripScroll(dragStartScrollX + (dragStartPageX - e.pageX), false);
  };

  const finishStripDrag = (withMomentum: boolean) => {
    if (!isStripDragging()) return;
    isStripDragging.set(false);
    suppressPressUntil = Date.now() + 80;
    const v = withMomentum ? computeStripVelocity() : 0;
    dragSamples = [];
    if (Math.abs(v) > 120) {
      startCoast(v);
    }
  };

  const handleStripWheel = (e: WheelEvent) => {
    // Allow vertical mouse wheel over the horizontal strip to scroll it sideways.
    if (Math.abs(e.delta.x) > 0.01 || Math.abs(e.delta.y) < 0.01) return;
    stopCoast();
    const scale = e.deltaMode === "lines" ? 28 : 1;
    applyStripScroll(currentStripX + e.delta.y * scale, false);
  };

  const stripHeight = isBottom ? 42 : 52;
  const itemSize = isBottom ? 30 : 40;
  const iconSize = isBottom ? 16 : 20;
  const itemGap = isBottom ? 6 : 8;
  const itemRadius = isBottom ? 8 : 10;

  return (
    <View
      style={{
        width: "100%",
        minWidth: 0,
        overflow: "hidden",
        backgroundColor: token("m3-surface-container-low"),
      }}
    >
      {isBottom ? <Divider /> : null}
      <View
        testID="home-category-strip-container"
        onTouchStartCapture={(e) => {
          if (e.pointerType === "mouse" || isBottom) stopCoast();
        }}
        onMoveShouldSetResponderCapture={handleStripMoveCapture}
        onResponderGrant={handleStripResponderGrant}
        onResponderMove={handleStripResponderMove}
        onResponderRelease={() => finishStripDrag(true)}
        onResponderTerminate={() => finishStripDrag(false)}
        onResponderTerminationRequest={() => false}
        onWheel={handleStripWheel}
        style={{
          width: "100%",
          height: stripHeight,
          position: "relative",
          overflow: "hidden",
          cursor: isStripDragging() ? "grabbing" : "grab",
        }}
      >
        <Scroll
          ref={(r) => {
            stripRef = r;
          }}
          testID="home-category-strip"
          horizontal
          scrollable={!isBottom}
          scrollbar={false}
          scrollEventThrottle={16}
          style={{ width: "100%", height: stripHeight, overflow: "hidden" }}
          onLayout={(e) => {
            syncStripBounds(e.bounds.size.width, stripContentWidth);
          }}
          onScroll={(e) => {
            syncStripBounds(e.size.width, e.contentSize.width);
            if (!isStripDragging() && coastRaf === 0 && Date.now() >= programmaticStripUntil) {
              currentStripX = e.offset.x;
              lastSentStripPx = Math.round(e.offset.x);
              stripScrollX.set(e.offset.x);
            }
          }}
          contentStyle={{
            flexDirection: "row",
            alignItems: "center",
            gap: itemGap,
            paddingLeft: 14,
            paddingRight: 14,
            paddingTop: isBottom ? 6 : 2,
            paddingBottom: isBottom ? 6 : 10,
          }}
        >
          <IconButton
            testID="quick-favorites"
            variant="tonal"
            size={isBottom ? "extraSmall" : "small"}
            shape="round"
            selected={liveSelection() === "favorites"}
            accessibilityLabel={strings(langSignal()).quickFavorites}
            onPress={() => {
              if (Date.now() < suppressPressUntil) return;
              activateQuickFilter("favorites");
            }}
          >
            <Icon source={STAR} size={iconSize} />
          </IconButton>

          <IconButton
            testID="quick-recent"
            variant="tonal"
            size={isBottom ? "extraSmall" : "small"}
            shape="round"
            selected={liveSelection() === "recent"}
            accessibilityLabel={strings(langSignal()).quickRecent}
            onPress={() => {
              if (Date.now() < suppressPressUntil) return;
              activateQuickFilter("recent");
            }}
          >
            <Icon source={SCHEDULE} size={iconSize} />
          </IconButton>

          {categoriesSignal().map((cat) => {
            const label = () => categoryLabel(cat, langSignal());
            const selected = () => liveSelection() === cat.id;
            return (
              <View
                testID={"strip-cat-" + cat.id}
                role="button"
                accessibilityLabel={label()}
                accessibilityState={{ selected: selected() }}
                onPress={() => {
                  if (Date.now() < suppressPressUntil) return;
                  activateCategoryJump(cat);
                }}
                style={{
                  width: itemSize,
                  height: itemSize,
                  borderRadius: itemRadius,
                  overflow: "hidden",
                  borderWidth: selected() ? (isBottom ? 2 : 3) : 1,
                  borderColor: selected()
                    ? token("m3-primary")
                    : token("m3-outline-variant"),
                  backgroundColor: token("m3-surface-container-highest"),
                }}
              >
                {categoryThumbSrc(cat) ? (
                  <Image
                    src={categoryThumbSrc(cat)!}
                    style={{ width: "100%", height: "100%", objectFit: "cover" }}
                  />
                ) : null}
              </View>
            );
          })}
        </Scroll>

        {/* Left edge fade mask */}
        <View
          testID="home-category-strip-fade-left"
          style={{
            position: "absolute",
            left: 0,
            top: 0,
            bottom: 0,
            width: STRIP_FADE_WIDTH,
            pointerEvents: "none",
            opacity: leftFadeOpacity(),
            backgroundImage: stripFadeGradient("to right"),
          }}
        />

        {/* Right edge fade mask */}
        <View
          testID="home-category-strip-fade-right"
          style={{
            position: "absolute",
            right: 0,
            top: 0,
            bottom: 0,
            width: STRIP_FADE_WIDTH,
            pointerEvents: "none",
            opacity: rightFadeOpacity(),
            backgroundImage: stripFadeGradient("to left"),
          }}
        />
      </View>
      {!isBottom ? <Divider /> : null}
    </View>
  );
}

const SLOT_FORMAT_OPTIONS: readonly { value: SlotSaveFormat; label: string }[] = [
  { value: "gif", label: "GIF" },
  { value: "png", label: "PNG" },
  { value: "jpeg", label: "JPEG" },
  { value: "webp", label: "WebP" },
];

function slotFormatLabel(fmt: SlotSaveFormat): string {
  switch (fmt) {
    case "gif":
      return "GIF";
    case "png":
      return "PNG";
    case "jpeg":
      return "JPEG";
    case "webp":
      return "WebP";
  }
}

/**
 * Shared compact 32dp floating-window top bar reused by both the main floating ball overlay
 * (`HomePage overlay`) and the share-plugin floating window (`SharePluginSurface`).
 */
export function OverlayTopBar(props: {
  onOpenMain?: () => void;
  onClose?: () => void;
  center?: JSX.Element;
  title?: string;
}) {
  return (
    <View
      testID="overlay-appbar"
      style={{
        width: "100%",
        height: 32,
        paddingLeft: 4,
        paddingRight: 4,
        flexDirection: "row",
        alignItems: "center",
        justifyContent: "space-between",
        backgroundColor: token("m3-surface-container-low"),
      }}
    >
      <View
        testID="overlay-open-main"
        role="button"
        accessibilityLabel={strings(langSignal()).floatingOpenMain}
        onPress={() => {
          if (props.onOpenMain) {
            props.onOpenMain();
          } else if (host.available()) {
            host.post("open_main", true);
          }
        }}
        style={{
          width: 32,
          height: 32,
          borderRadius: 16,
          alignItems: "center",
          justifyContent: "center",
        }}
      >
        <Icon source={FULLSCREEN} size={16} color="onSurfaceVariant" />
      </View>
      <View
        style={{
          flex: 1,
          height: 32,
          alignItems: "center",
          justifyContent: "center",
        }}
      >
        {props.center ?? (
          <Text
            style={{
              ...M3.typography("labelLargeEmphasized"),
              color: token("m3-on-surface"),
            }}
          >
            {props.title ?? strings(langSignal()).brand}
          </Text>
        )}
      </View>
      <View
        testID="overlay-close"
        role="button"
        accessibilityLabel={strings(langSignal()).floatingClosePanel}
        onPress={() => {
          if (props.onClose) {
            props.onClose();
          } else if (host.available()) {
            host.post("panel_close", true);
          }
        }}
        style={{
          width: 32,
          height: 32,
          borderRadius: 16,
          alignItems: "center",
          justifyContent: "center",
        }}
      >
        <Icon source={CLOSE} size={16} color="onSurfaceVariant" />
      </View>
    </View>
  );
}

export function Header(props?: { showCategoryStrip?: boolean; overlay?: boolean }) {
  const showCategoryStrip = props?.showCategoryStrip !== false;
  const isOverlay = props?.overlay === true;

  if (isOverlay) {
    return (
      <View
        style={{
          width: "100%",
          minWidth: 0,
          overflow: "hidden",
          backgroundColor: token("m3-surface-container-low"),
        }}
      >
        <OverlayTopBar
          center={
            <Menu
              testID="overlay-format-menu"
              presentation="popover"
              placement="bottom"
              align="center"
              trigger={
                <View
                  testID="overlay-format-trigger"
                  role="button"
                  accessibilityLabel={strings(langSignal()).slotFormatTitle}
                  style={{
                    height: 26,
                    paddingLeft: 10,
                    paddingRight: 6,
                    borderRadius: 13,
                    flexDirection: "row",
                    alignItems: "center",
                    justifyContent: "center",
                    gap: 2,
                  }}
                >
                  <Text
                    style={{
                      ...M3.typography("labelLargeEmphasized"),
                      color: token("m3-on-surface"),
                    }}
                  >
                    {(() => {
                      const fmt = slotFormatLabel(effectiveOverlayFormat());
                      const fg = foregroundAppSignal();
                      return fg?.label ? `${fmt} · ${fg.label}` : fmt;
                    })()}
                  </Text>
                  <Icon source={ARROW_DROP_DOWN} size={16} color="onSurfaceVariant" />
                </View>
              }
            >
              {SLOT_FORMAT_OPTIONS.map((opt) => (
                <MenuItem
                  testID={"overlay-format-opt-" + opt.value}
                  label={opt.label}
                  checked={effectiveOverlayFormat() === opt.value}
                  leadingIcon={
                    effectiveOverlayFormat() === opt.value
                      ? <Icon source={CHECK} size={18} color="primary" />
                      : undefined
                  }
                  onSelect={() => void selectOverlayFormatWithHabit(opt.value)}
                />
              ))}
            </Menu>
          }
        />
        <View
          style={{
            width: "100%",
            paddingLeft: 12,
            paddingRight: 12,
            paddingTop: 2,
            paddingBottom: 6,
            flexDirection: "row",
            alignItems: "center",
          }}
        >
          <SearchPill fullWidth />
        </View>
        {showCategoryStrip ? <CategoryStrip position="top" /> : <Divider />}
      </View>
    );
  }

  return (
    <View
      style={{
        width: "100%",
        minWidth: 0,
        overflow: "hidden",
        backgroundColor: token("m3-surface-container-low"),
      }}
    >
      {/* Row 1: Top App Bar — replaced in-place by SelectionTopBar during multi-select */}
      <If when={selectionModeSignal()}>
        <SelectionTopBar />
      </If>
      <If when={!selectionModeSignal()}>
        <AppBar
          testID="moemo-appbar"
          variant="small"
          containerColor="surfaceContainerLow"
          title={strings(langSignal()).brand}
        >
          <SearchPill />
          <ThemeToggleButton variant="text" size="small" />
        </AppBar>
      </If>

      {/* Row 2: Horizontal quick-access controls + scroll-synced category thumbnail strip */}
      {showCategoryStrip ? <CategoryStrip position="top" /> : <Divider />}
    </View>
  );
}

/** Material 3 SearchView modal triggered from the Home search pill. */
export function HomeSearchOverlay() {
  const matched = () => {
    const list = categoriesSignal();
    const q = searchQuerySignal().trim().toLowerCase();
    if (!q) return list;
    return list.filter(
      (c) =>
        categoryLabel(c, "zh").toLowerCase().includes(q) ||
        categoryLabel(c, "en").toLowerCase().includes(q) ||
        c.labelZh.toLowerCase().includes(q) ||
        c.labelEn.toLowerCase().includes(q),
    );
  };

  return (
    <SearchView
      open={searchOpenSignal()}
      value={searchQuerySignal()}
      placeholder={strings(langSignal()).searchPlaceholder}
      accessibilityLabel={strings(langSignal()).searchPlaceholder}
      onChange={(e) => searchQuerySignal.set(e.value)}
      onClear={() => searchQuerySignal.set("")}
      onDismiss={() => searchOpenSignal.set(false)}
    >
      <View style={{ padding: 16, gap: 12 }}>
        <Text
          style={{
            ...M3.typography("labelMedium"),
            color: token("m3-on-surface-variant"),
          }}
        >
          {matched().length > 0
            ? strings(langSignal()).searchEmpty
            : strings(langSignal()).searchNoMatch}
        </Text>
        <If when={matched().length > 0}>
          <List variant="segmented">
            {matched().map((cat) => (
              <ListItem
                headline={categoryLabel(cat, langSignal())}
                supportingText={strings(langSignal()).itemsCount(cat.count)}
                leading={
                  <View
                    style={{
                      width: 40,
                      height: 40,
                      borderRadius: 10,
                      overflow: "hidden",
                      backgroundColor: token("m3-surface-container-highest"),
                    }}
                  >
                    {categoryThumbSrc(cat) ? (
                      <Image
                        src={categoryThumbSrc(cat)!}
                        style={{ width: 40, height: 40, objectFit: "cover" }}
                      />
                    ) : null}
                  </View>
                }
                trailing={<Icon source={CHEVRON_RIGHT} size={20} color="onSurfaceVariant" />}
                interactive
                onPress={() => {
                  activateCategoryJump(cat);
                  searchOpenSignal.set(false);
                }}
              />
            ))}
          </List>
        </If>
      </View>
    </SearchView>
  );
}
