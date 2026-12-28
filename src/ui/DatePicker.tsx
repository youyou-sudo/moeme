// Material 3 Expressive category navigator card under the floating category pill,
// stepping between category albums or jumping to the full Categories page.

import { signal, Text, token, View } from "nsh";
import { Button, Card, Divider, Icon, IconButton, M3 } from "nsh-m3";
import { CATEGORY, CHECK, CHEVRON_LEFT, CHEVRON_RIGHT, SELL } from "nsh-m3/icons/outlined";
import { DAY_SIZE } from "../grid/constants";
import { engine, hudSignal, langSignal } from "../grid/engine";
import { strings } from "../i18n";
import {
  activeTabSignal,
  categoriesSignal,
  categoryForRecord,
  categoryLabel,
  isOverlaySurface,
  searchOpenSignal,
  selectCategory,
  type CategoryItem,
} from "./state";

/** Whether the floating category navigator panel is open. */
export const datePanelSignal = signal(false);

/** The day group the wall's centre record belongs to, read at call time. */
export function currentDay(): number {
  return Math.floor(hudSignal().dateIndex / DAY_SIZE);
}

function navigableCategories(): readonly CategoryItem[] {
  const all = categoriesSignal();
  const nonEmpty = all.filter((c) => c.count > 0);
  return nonEmpty.length > 0 ? nonEmpty : all;
}

function currentCategoryIndex(): number {
  const list = navigableCategories();
  const cat = categoryForRecord(hudSignal().dateIndex);
  if (!cat) return 0;
  return Math.max(0, list.findIndex((c) => c.id === cat.id));
}

function jumpToCategoryIndex(index: number) {
  const list = navigableCategories();
  if (list.length === 0) return;
  const clamped = Math.max(0, Math.min(list.length - 1, index));
  const target = list[clamped];
  selectCategory(target.id);
  if (target.count > 0) {
    engine.jumpToIndex(target.startIndex);
  }
}

export function DatePicker() {
  return (
    <Card
      role="group"
      accessibilityLabel={strings(langSignal()).categoryPicker}
      variant="elevated"
      shape="extraLarge"
      elevation="level3"
      containerColor="surfaceContainerHigh"
      style={{
        position: "absolute",
        top: 52,
        left: 16,
        width: 244,
        padding: 14,
        gap: 10,
      }}
    >
      <View
        style={{
          flexDirection: "row",
          alignItems: "center",
          justifyContent: "space-between",
          gap: 8,
        }}
      >
        <View style={{ flexDirection: "row", alignItems: "center", gap: 8, flex: 1 }}>
          <Icon source={SELL} size={18} color="primary" />
          <Text
            style={{
              ...M3.typography("titleSmallEmphasized"),
              color: token("m3-on-surface"),
            }}
          >
            {(() => {
              const cat = navigableCategories()[currentCategoryIndex()];
              return cat ? categoryLabel(cat, langSignal()) : strings(langSignal()).quickAll;
            })()}
          </Text>
        </View>
        <IconButton
          variant="tonal"
          size="extraSmall"
          accessibilityLabel={strings(langSignal()).openCategories}
          onPress={() => {
            datePanelSignal.set(false);
            if (isOverlaySurface()) {
              searchOpenSignal.set(true);
            } else {
              activeTabSignal.set("categories");
            }
          }}
        >
          <Icon source={CATEGORY} size={16} />
        </IconButton>
      </View>
      <Divider />
      <View style={{ flexDirection: "row", gap: 8 }}>
        <Button
          variant="tonal"
          size="extraSmall"
          shape="round"
          label={strings(langSignal()).previousCategory}
          leadingIcon={<Icon source={CHEVRON_LEFT} size={16} />}
          disabled={currentCategoryIndex() <= 0}
          onPress={() => jumpToCategoryIndex(currentCategoryIndex() - 1)}
          style={{ flex: 1 }}
        />
        <Button
          variant="tonal"
          size="extraSmall"
          shape="round"
          label={strings(langSignal()).nextCategory}
          trailingIcon={<Icon source={CHEVRON_RIGHT} size={16} />}
          disabled={currentCategoryIndex() + 1 >= navigableCategories().length}
          onPress={() => jumpToCategoryIndex(currentCategoryIndex() + 1)}
          style={{ flex: 1 }}
        />
      </View>
      <Button
        variant="filled"
        size="small"
        shape="round"
        label={strings(langSignal()).done}
        leadingIcon={<Icon source={CHECK} size={18} />}
        onPress={() => datePanelSignal.set(false)}
      />
    </Card>
  );
}
