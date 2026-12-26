/*******************************************************************************
 * Copyright (c) 2025 Red Hat Inc. and others.
 *
 * This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v. 2.0 which is available at
 * http://www.eclipse.org/legal/epl-2.0, or the Apache License, Version 2.0
 * which is available at https://www.apache.org/licenses/LICENSE-2.0.
 *
 * SPDX-License-Identifier: EPL-2.0 OR Apache-2.0
 *
 * Contributors:
 *     Red Hat Inc. - initial API and implementation
 *******************************************************************************/
package com.redhat.devtools.lsp4ij.ui;

import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.application.ModalityState;
import com.intellij.openapi.ui.popup.IPopupChooserBuilder;
import com.intellij.openapi.ui.popup.JBPopup;
import com.intellij.openapi.ui.popup.PopupChooserBuilder;
import com.intellij.openapi.ui.popup.util.PopupUtil;
import com.intellij.ui.CollectionListModel;
import com.intellij.ui.ColoredListCellRenderer;
import com.intellij.ui.SimpleColoredComponent;
import com.intellij.ui.SimpleTextAttributes;
import com.intellij.ui.components.JBList;
import com.intellij.ui.speedSearch.SpeedSearchSupply;
import com.intellij.ui.speedSearch.SpeedSearchUtil;
import com.intellij.util.ui.UIUtil;
import org.jetbrains.annotations.ApiStatus;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import javax.swing.*;
import javax.swing.event.ListDataEvent;
import javax.swing.event.ListDataListener;
import java.awt.*;
import java.util.Collection;
import java.util.Comparator;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.Predicate;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/**
 * A reusable popup UI component that displays a searchable list of items of type {@code T}.
 * <p>
 * This component allows customization of how items are identified, displayed, and selected.
 * It provides automatic search/filtering via IntelliJ’s {@link IPopupChooserBuilder}
 * and highlights matching text. The search finds an item by its name, its id or one of its search terms.
 * </p>
 *
 * @param <T> the type of items displayed in the list
 *
 */
public class ChooseItemPopupUI<T> {

    private final @NotNull String title;
    private final @NotNull List<T> items;
    private final @NotNull Function<T, String> idProvider;
    private final @NotNull Function<T, String> nameProvider;
    private final @NotNull Function<T, ? extends Collection<String>> searchTermsProvider;
    private final @NotNull Consumer<T> onItemSelected;
    private JBPopup popup;

    public ChooseItemPopupUI(@NotNull String title,
                             @NotNull List<T> items,
                             @NotNull Function<T, String> idProvider,
                             @NotNull Function<T, String> nameProvider,
                             @NotNull Consumer<T> onItemSelected) {
        this(title, items, idProvider, nameProvider, item -> List.of(), onItemSelected);
    }

    /**
     * Creates a popup whose search also finds an item by the given terms, which the list doesn't show.
     *
     * @param title               the title of the popup.
     * @param items               the items to choose from.
     * @param idProvider          gives the id of an item, which the list shows after its name.
     * @param nameProvider        gives the name of an item.
     * @param searchTermsProvider gives the other terms by which the search finds an item, as the languages of a
     *                            template.
     * @param onItemSelected      called with the item that is chosen.
     */
    public ChooseItemPopupUI(@NotNull String title,
                             @NotNull List<T> items,
                             @NotNull Function<T, String> idProvider,
                             @NotNull Function<T, String> nameProvider,
                             @NotNull Function<T, ? extends Collection<String>> searchTermsProvider,
                             @NotNull Consumer<T> onItemSelected) {
        this.title = title;
        this.items = items;
        this.idProvider = idProvider;
        this.nameProvider = nameProvider;
        this.searchTermsProvider = searchTermsProvider;
        this.onItemSelected = onItemSelected;
    }

    public void show(@NotNull Component parent) {
        createPopup();

        // Get the button's location on screen
        Point location = parent.getLocationOnScreen();
        // Calculate position just to the right of the button
        int x = location.x + parent.getWidth();
        int y = location.y;
        // Show the popup at the calculated screen coordinates
        popup.showInScreenCoordinates(parent, new Point(x, y));
    }

    /**
     * Creates the popup which {@link #show(Component)} shows, without showing it, as the screenshots of the
     * documentation render it.
     *
     * @return the popup, which a choice of an item closes.
     */
    @ApiStatus.Internal
    public @NotNull JBPopup createPopup() {
        // A list of its own, as JBPopupFactory.createPopupChooserBuilder makes it, whose items the popup orders as the
        // search changes
        CollectionListModel<T> model = new CollectionListModel<>(items);
        JBList<T> list = new JBList<>(model);
        PopupUtil.applyNewUIBackground(list);
        IPopupChooserBuilder<T> builder = new PopupChooserBuilder<>(list)
                .setRenderer(new ColoredListCellRenderer<>() {
                    @Override
                    protected void customizeCellRenderer(@NotNull JList<? extends T> list, T value, int index, boolean selected, boolean hasFocus) {
                        customizeRow(this, list, value, selected);
                        setToolTipText(getToolTip(list, value));
                    }
                })
                .setTitle(title)
                .setMovable(true)
                .setResizable(true)
                .setRequestFocus(true)
                .setNamerForFiltering(this::getFilterText)
                .setItemsChosenCallback(selectedElements -> {
                    if (!selectedElements.isEmpty()) {
                        onItemSelected.accept(selectedElements.iterator().next());
                        if (popup != null) popup.closeOk(null);
                    }
                });

        String adText = getAdText(items.size(), items.size());
        if (adText != null) {
            builder.setAdText(adText);
        }
        popup = builder.createPopup();
        if (adText != null) {
            updateAdTextWhenFiltered(popup);
        }
        orderBySearchRank(list, model);
        return popup;
    }

    /**
     * Returns where the given search finds the given item, as a rank: the list shows the items which the search finds
     * by their rank, the lowest first, and those of one rank in their order. Every item has the same rank by default.
     *
     * @param item    the item.
     * @param search  the text of the search, which isn't blank.
     * @param matches whether the search matches a given text of the item, as it filters the list.
     * @return the rank of the item.
     */
    @ApiStatus.Internal
    protected int getSearchRank(@NotNull T item, @NotNull String search, @NotNull Predicate<String> matches) {
        return 0;
    }

    /**
     * Orders the items of the given list by their rank for the search ({@link #getSearchRank}) as the search changes,
     * which then filters them in that order, and selects the first once the platform has selected its own: the one
     * which Enter chooses.
     */
    private void orderBySearchRank(@NotNull JList<T> list, @NotNull CollectionListModel<T> model) {
        SpeedSearchSupply search = SpeedSearchSupply.getSupply(list, true);
        if (search == null) {
            return;
        }
        search.addChangeListener(event -> {
            if (!SpeedSearchSupply.ENTERED_PREFIX_PROPERTY_NAME.equals(event.getPropertyName())) {
                return;
            }
            String text = search.getEnteredPrefix();
            List<T> order = items;
            if (text != null && !text.isBlank()) {
                Predicate<String> matches = term -> search.matchingFragments(term) != null;
                // Each rank once, rather than at each comparison
                Map<T, Integer> ranks = new IdentityHashMap<>();
                items.forEach(item -> ranks.put(item, getSearchRank(item, text, matches)));
                order = items.stream().sorted(Comparator.comparingInt(ranks::get)).toList();
            }
            if (!order.equals(model.getItems())) {
                model.replaceAll(order);
            }
            // Once the platform, which is told after this, has filtered the list and selected the first item whose
            // name starts with the search: the first item is selected then, which Enter chooses
            ApplicationManager.getApplication().invokeLater(() -> {
                if (Objects.equals(text, search.getEnteredPrefix()) && list.getModel().getSize() > 0) {
                    list.setSelectedIndex(0);
                    list.ensureIndexIsVisible(0);
                }
            }, ModalityState.stateForComponent(list));
        });
    }

    /**
     * Shows the given item in its row of the list, with what the search matched highlighted: its name and its id, in
     * grey, by default, with the matches in its name highlighted.
     *
     * @param row      the row, which the item's texts are appended to.
     * @param list     the list of the popup, whose search the highlighting shows.
     * @param item     the item of the row.
     * @param selected whether the row is selected.
     */
    @ApiStatus.Internal
    protected void customizeRow(@NotNull SimpleColoredComponent row,
                                @NotNull JList<? extends T> list,
                                @NotNull T item,
                                boolean selected) {
        row.append(nameProvider.apply(item), SimpleTextAttributes.REGULAR_ATTRIBUTES);
        row.append(" - ", SimpleTextAttributes.REGULAR_ATTRIBUTES);
        row.append(idProvider.apply(item), SimpleTextAttributes.GRAY_ATTRIBUTES);
        SpeedSearchUtil.applySpeedSearchHighlighting(list, row, true, selected);
    }

    /**
     * Returns the tooltip of the row of the given item, none by default.
     *
     * @param list the list of the popup, whose search the tooltip can show.
     * @param item the item of the row.
     * @return the tooltip, in HTML, or null for none.
     */
    @ApiStatus.Internal
    protected @Nullable String getToolTip(@NotNull JList<? extends T> list, @NotNull T item) {
        return null;
    }

    /**
     * Returns the text at the bottom of the popup, for the number of items which the search shows, none by default.
     *
     * @param shown the number of items which the list shows, as the search finds them.
     * @param total the number of items.
     * @return the text, or null for none: the popup then has none, whatever the search.
     */
    @ApiStatus.Internal
    protected @Nullable String getAdText(int shown, int total) {
        return null;
    }

    /**
     * Returns the items to choose from, in their order in the list.
     */
    @ApiStatus.Internal
    protected @NotNull List<T> getItems() {
        return items;
    }

    /**
     * Changes the text at the bottom of the given popup as the search changes what its list shows.
     */
    private void updateAdTextWhenFiltered(@NotNull JBPopup popup) {
        JList<?> list = UIUtil.findComponentOfType(popup.getContent(), JList.class);
        if (list == null) {
            return;
        }
        ListModel<?> model = list.getModel();
        model.addListDataListener(new ListDataListener() {
            @Override
            public void intervalAdded(ListDataEvent e) {
                update();
            }

            @Override
            public void intervalRemoved(ListDataEvent e) {
                update();
            }

            @Override
            public void contentsChanged(ListDataEvent e) {
                update();
            }

            private void update() {
                String adText = getAdText(model.getSize(), items.size());
                if (adText != null) {
                    popup.setAdText(adText, SwingConstants.LEFT);
                }
            }
        });
    }

    /**
     * Returns the text which the search matches for the given item: its name, its id and its search terms, joined by
     * the hard separator of the speed search, which a match doesn't cross, so that each is matched on its own, as the
     * name was alone, rather than with letters of the next ones.
     */
    private @NotNull String getFilterText(@NotNull T item) {
        return Stream.concat(Stream.of(nameProvider.apply(item), idProvider.apply(item)),
                        searchTermsProvider.apply(item).stream())
                .filter(Objects::nonNull)
                .collect(Collectors.joining(SpeedSearchUtil.getDefaultHardSeparators()));
    }
}
