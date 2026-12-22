package com.coffeeshop.catalog;

import java.util.List;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class CatalogService {

    private final CatalogRepository repository;

    public CatalogService(CatalogRepository repository) {
        this.repository = repository;
    }

    @Transactional(readOnly = true)
    public MenuResponse menu() {
        CatalogSnapshot snapshot = repository.loadSnapshot();
        List<MenuItemView> menuItems = snapshot.items().stream()
                .filter(CatalogItem::active)
                .map(item -> new MenuItemView(
                        item.id(), item.categoryId(), item.name(), item.priceMinor(),
                        item.currency(), item.availableStock(), item.availableStock() > 0))
                .toList();
        List<ComboOfferView> offers = snapshot.activeOffers().stream()
                .map(offer -> new ComboOfferView(
                        offer.id(), offer.name(), offer.firstItemId(), offer.secondItemId(),
                        offer.bundlePriceMinor(), offer.active()))
                .toList();
        return new MenuResponse(snapshot.currency(), snapshot.categories(), menuItems, offers);
    }
}
