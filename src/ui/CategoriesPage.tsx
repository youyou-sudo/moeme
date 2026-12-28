// Material 3 Expressive Categories page for browsing quick views and sticker/photo albums.
// Selection state is independent of Home; tapping any item opens a standalone CategoryDetailPage.

import { Image, Scroll, Text, token, View } from "nsh";
import {
  AppBar,
  Card,
  Divider,
  Icon,
  List,
  ListItem,
  M3,
  ThemeToggleButton,
} from "nsh-m3";
import {
  CHEVRON_RIGHT,
  FOLDER,
  SCHEDULE,
  STAR,
} from "nsh-m3/icons/outlined";
import { DAY_SIZE } from "../grid/constants";
import { langSignal } from "../grid/engine";
import { wallCountSignal } from "../grid/photos";
import { strings } from "../i18n";
import { CategoryDetailPage } from "./CategoryDetailPage";
import {
  categoriesSignal,
  categoryDetailSignal,
  categoryLabel,
  categoryThumbSrc,
  importedTotalCountSignal,
  openCategoryDetail,
} from "./state";

export function CategoriesPage() {
  const quickItems = () => {
    const total = wallCountSignal();
    const imported = importedTotalCountSignal();
    return [
      {
        id: "all",
        titleZh: "全部",
        titleEn: "All",
        label: strings(langSignal()).quickAll,
        startIndex: 0,
        count: total,
        icon: FOLDER,
      },
      {
        id: "favorites",
        titleZh: "收藏",
        titleEn: "Favorites",
        label: strings(langSignal()).quickFavorites,
        startIndex: 0,
        count: Math.min(total, 72),
        icon: STAR,
      },
      {
        id: "recent",
        titleZh: "最近",
        titleEn: "Recent",
        label: strings(langSignal()).quickRecent,
        startIndex: imported > 0 ? 0 : 2 * DAY_SIZE,
        count: imported > 0 ? Math.min(total, Math.max(imported, 36)) : 36,
        icon: SCHEDULE,
      },
    ];
  };

  return (
    <View style={{ flex: 1, backgroundColor: token("m3-surface") }}>
      <If when={categoryDetailSignal() !== null}>
        {(() => {
          const target = categoryDetailSignal();
          return target ? <CategoryDetailPage target={target} /> : null;
        })()}
      </If>

      <If when={categoryDetailSignal() === null}>
        <View style={{ flex: 1, backgroundColor: token("m3-surface") }}>
          <AppBar
            testID="categories-appbar"
            variant="small"
            containerColor="surfaceContainerLow"
            title={strings(langSignal()).categoriesTitle}
          >
            <ThemeToggleButton variant="text" size="small" />
          </AppBar>
          <Divider />

          <Scroll
            style={{ flex: 1, backgroundColor: token("m3-surface") }}
            contentStyle={{ padding: 16, gap: 16, paddingBottom: 24 }}
          >
            <View style={{ gap: 10 }}>
              <Text
                style={{
                  ...M3.typography("titleSmall"),
                  color: token("m3-on-surface-variant"),
                }}
              >
                {strings(langSignal()).quickAccessSection}
              </Text>
              <View style={{ flexDirection: "row", gap: 10 }}>
                {quickItems().map((item) => (
                  <View
                    testID={"cat-quick-" + item.id}
                    role="button"
                    accessibilityLabel={item.label}
                    onPress={() =>
                      openCategoryDetail({
                        id: item.id,
                        titleZh: item.titleZh,
                        titleEn: item.titleEn,
                        startIndex: item.startIndex,
                        count: item.count,
                      })
                    }
                    style={{ flex: 1 }}
                  >
                    <Card
                      variant="filled"
                      shape="large"
                      containerColor="surfaceContainerHigh"
                      style={{ padding: 12, gap: 6, alignItems: "flex-start" }}
                    >
                      <Icon source={item.icon} size={22} color="primary" />
                      <Text
                        style={{
                          ...M3.typography("titleSmall"),
                          color: token("m3-on-surface"),
                        }}
                      >
                        {item.label}
                      </Text>
                      <Text
                        style={{
                          ...M3.typography("labelMedium"),
                          color: token("m3-on-surface-variant"),
                          fontVariant: ["tabular-nums"],
                        }}
                      >
                        {strings(langSignal()).itemsCount(item.count)}
                      </Text>
                    </Card>
                  </View>
                ))}
              </View>
            </View>

            <View style={{ gap: 10 }}>
              <Text
                style={{
                  ...M3.typography("titleSmall"),
                  color: token("m3-on-surface-variant"),
                }}
              >
                {strings(langSignal()).albumsSection}
              </Text>
              <List variant="segmented">
                {categoriesSignal().map((cat) => (
                  <ListItem
                    testID={"cat-album-" + cat.id}
                    headline={categoryLabel(cat, langSignal())}
                    supportingText={strings(langSignal()).itemsCount(cat.count)}
                    leading={
                      <View
                        style={{
                          width: 44,
                          height: 44,
                          borderRadius: 12,
                          overflow: "hidden",
                          backgroundColor: token("m3-surface-container-highest"),
                        }}
                      >
                        <Image
                          src={categoryThumbSrc(cat)}
                          style={{ width: 44, height: 44, objectFit: "cover" }}
                        />
                      </View>
                    }
                    trailing={<Icon source={CHEVRON_RIGHT} size={20} color="onSurfaceVariant" />}
                    interactive
                    onPress={() =>
                      openCategoryDetail({
                        id: "album-" + cat.id,
                        titleZh: categoryLabel(cat, "zh"),
                        titleEn: categoryLabel(cat, "en"),
                        startIndex: cat.startIndex,
                        count: cat.count,
                      })
                    }
                  />
                ))}
              </List>
            </View>
          </Scroll>
        </View>
      </If>
    </View>
  );
}
