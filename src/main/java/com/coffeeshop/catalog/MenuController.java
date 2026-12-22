package com.coffeeshop.catalog;

import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping(path = "/api/v1/menu", produces = MediaType.APPLICATION_JSON_VALUE)
public class MenuController {

    private final CatalogService catalogService;

    public MenuController(CatalogService catalogService) {
        this.catalogService = catalogService;
    }

    @GetMapping
    public MenuResponse menu() {
        return catalogService.menu();
    }
}
