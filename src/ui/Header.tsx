// Material 3 Expressive 2-tier Home header:
// 1. AppBar ("moemo" + compact search pill + theme toggle)
// 2. Horizontal quick-access icons (Favorites, Recent, All) + scroll-synced category thumbnail strip
// Paired with M3 SearchView overlay.

import {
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
  SearchView,
  ThemeToggleButton,
} from "nsh-m3";
import {
  CHEVRON_RIGHT,
  CLOSE,
  FOLDER,
  FULLSCREEN,
  SCHEDULE,
  SEARCH,
  STAR,
} from "nsh-m3/icons/outlined";
import { DAY_SIZE } from "../grid/constants";
import { engine, hudSignal, langSignal } from "../grid/engine";
import { strings } from "../i18n";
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
} from "./state";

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
function estimatedStripContentWidth(isBottom = false): number {
  const itemCount = 3 + categoriesSignal().length;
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

/** Horizontal quick-access controls + scroll-synced category thumbnail strip. */
export function CategoryStrip(props?: { position?: "top" | "bottom" }) {
  const isBottom = props?.position === "bottom";
  let stripRef: ScrollRef | null = null;
  let stripWidth = 0;
  let stripContentWidth = estimatedStripContentWidth(isBottom);
  let maxScrollVal = 0;

  const stripScrollX = signal(0);
  const stripMaxScrollX = signal(0);
  const isMouseDragging = signal(false);

  // Mouse drag-to-scroll state (desktop); native touch scrolling stays untouched.
  let dragStartPageX = 0;
  let dragStartScrollX = 0;
  let dragLastPageX = 0;
  let dragLastTime = 0;
  let dragVelocityX = 0;
  let suppressPressUntil = 0;
  let coastRaf = 0;

  const stopCoast = () => {
    if (coastRaf) {
      cancelAnimationFrame(coastRaf);
      coastRaf = 0;
    }
  };

  const clampStripX = (x: number) => Math.max(0, Math.min(maxScrollVal, x));

  const syncStripBounds = (viewportW: number, contentW: number) => {
    stripWidth = viewportW;
    stripContentWidth = Math.max(contentW, estimatedStripContentWidth(isBottom));
    maxScrollVal = Math.max(0, stripContentWidth - stripWidth);
    stripMaxScrollX.set(maxScrollVal);
  };

  const applyStripScroll = (x: number, animated = false) => {
    const clamped = clampStripX(x);
    stripScrollX.set(clamped);
    stripRef?.scrollTo({ x: clamped, animated });
  };

  const startCoast = (initialVelocity: number) => {
    stopCoast();
    let v = Math.max(-2400, Math.min(2400, initialVelocity));
    let lastTs = 0;
    const step = (ts: number) => {
      if (!lastTs) {
        lastTs = ts;
        coastRaf = requestAnimationFrame(step);
        return;
      }
      const dt = Math.min(0.05, Math.max(0.001, (ts - lastTs) / 1000));
      lastTs = ts;
      const next = stripScrollX() + v * dt;
      const clamped = clampStripX(next);
      stripScrollX.set(clamped);
      stripRef?.scrollTo({ x: clamped, animated: false });
      v *= Math.exp(-6.5 * dt);
      if (Math.abs(v) < 18 || clamped !== next) {
        coastRaf = 0;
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
      const itemCenter = 14 + 3 * step + idx * step + step / 2;
      const targetX = clampStripX(itemCenter - stripWidth / 2);
      stripScrollX.set(targetX);
      stripRef.scrollTo({ x: targetX, animated: true });
    } else {
      stripScrollX.set(0);
      stripRef.scrollTo({ x: 0, animated: true });
    }
  });

  const handleStripMoveCapture = (
    e: GestureResponderEvent,
    g: ResponderGestureState,
  ) => {
    if (e.pointerType !== "mouse") return false;
    return Math.abs(g.dx) > STRIP_DRAG_THRESHOLD && Math.abs(g.dx) >= Math.abs(g.dy);
  };

  const handleStripResponderGrant = (e: GestureResponderEvent) => {
    stopCoast();
    isMouseDragging.set(true);
    dragStartPageX = e.pageX;
    dragStartScrollX = stripScrollX();
    dragLastPageX = e.pageX;
    dragLastTime = e.timestamp;
    dragVelocityX = 0;
    return true;
  };

  const handleStripResponderMove = (e: GestureResponderEvent) => {
    if (!isMouseDragging()) return;
    const now = e.timestamp;
    const dt = Math.max(1, now - dragLastTime) / 1000;
    const stepDx = dragLastPageX - e.pageX;
    dragVelocityX = dragVelocityX * 0.55 + (stepDx / dt) * 0.45;
    dragLastPageX = e.pageX;
    dragLastTime = now;
    applyStripScroll(dragStartScrollX + (dragStartPageX - e.pageX), false);
  };

  const finishStripDrag = (withMomentum: boolean) => {
    if (!isMouseDragging()) return;
    isMouseDragging.set(false);
    suppressPressUntil = Date.now() + 80;
    if (withMomentum && Math.abs(dragVelocityX) > 120) {
      startCoast(dragVelocityX);
    }
    dragVelocityX = 0;
  };

  const handleStripWheel = (e: WheelEvent) => {
    // Allow vertical mouse wheel over the horizontal strip to scroll it sideways.
    if (Math.abs(e.delta.x) > 0.01 || Math.abs(e.delta.y) < 0.01) return;
    stopCoast();
    const scale = e.deltaMode === "lines" ? 28 : 1;
    applyStripScroll(stripScrollX() + e.delta.y * scale, false);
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
          if (e.pointerType === "mouse") stopCoast();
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
          cursor: isMouseDragging() ? "grabbing" : "grab",
        }}
      >
        <Scroll
          ref={(r) => {
            stripRef = r;
          }}
          testID="home-category-strip"
          horizontal
          scrollbar={false}
          scrollEventThrottle={16}
          style={{ width: "100%", height: stripHeight, overflow: "hidden" }}
          onLayout={(e) => {
            syncStripBounds(e.bounds.size.width, stripContentWidth);
          }}
          onScroll={(e) => {
            stripScrollX.set(e.offset.x);
            syncStripBounds(e.size.width, e.contentSize.width);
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
              selectQuickView("favorites", 0, hudSignal().dateIndex);
              engine.jumpToIndex(0);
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
              selectQuickView("recent", 0, hudSignal().dateIndex);
              engine.jumpToIndex(0);
            }}
          >
            <Icon source={SCHEDULE} size={iconSize} />
          </IconButton>

          <IconButton
            testID="quick-all"
            variant="tonal"
            size={isBottom ? "extraSmall" : "small"}
            shape="round"
            selected={liveSelection() !== "favorites" && liveSelection() !== "recent"}
            accessibilityLabel={strings(langSignal()).quickAll}
            onPress={() => {
              if (Date.now() < suppressPressUntil) return;
              selectQuickView("all", 0, hudSignal().dateIndex);
              engine.jumpToIndex(0);
            }}
          >
            <Icon source={FOLDER} size={iconSize} />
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
                  selectCategory(cat.id);
                  if (cat.count > 0) {
                    engine.jumpToIndex(cat.startIndex);
                  }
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
                <Image
                  src={categoryThumbSrc(cat)}
                  style={{ width: "100%", height: "100%", objectFit: "cover" }}
                />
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
        <AppBar
          testID="overlay-appbar"
          variant="centerAligned"
          containerColor="surfaceContainerLow"
          title={strings(langSignal()).brand}
          navigation={
            <IconButton
              testID="overlay-open-main"
              variant="text"
              size="small"
              accessibilityLabel={strings(langSignal()).floatingOpenMain}
              onPress={() => {
                if (host.available()) host.post("open_main", true);
              }}
            >
              <Icon source={FULLSCREEN} size={18} />
            </IconButton>
          }
        >
          <IconButton
            testID="overlay-close"
            variant="text"
            size="small"
            accessibilityLabel={strings(langSignal()).floatingClosePanel}
            onPress={() => {
              if (host.available()) host.post("panel_close", true);
            }}
          >
            <Icon source={CLOSE} size={18} />
          </IconButton>
        </AppBar>
        <View
          style={{
            width: "100%",
            paddingLeft: 12,
            paddingRight: 12,
            paddingTop: 4,
            paddingBottom: 8,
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
      {/* Row 1: Top App Bar with compact search pill next to theme toggle */}
      <AppBar
        testID="moemo-appbar"
        variant="small"
        containerColor="surfaceContainerLow"
        title={strings(langSignal()).brand}
      >
        <SearchPill />
        <ThemeToggleButton variant="text" size="small" />
      </AppBar>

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
                    <Image
                      src={categoryThumbSrc(cat)}
                      style={{ width: 40, height: 40, objectFit: "cover" }}
                    />
                  </View>
                }
                trailing={<Icon source={CHEVRON_RIGHT} size={20} color="onSurfaceVariant" />}
                interactive
                onPress={() => {
                  selectCategory(cat.id);
                  if (cat.count > 0) {
                    engine.jumpToIndex(cat.startIndex);
                  }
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
