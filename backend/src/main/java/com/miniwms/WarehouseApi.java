package com.miniwms;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import java.net.URI;
import java.util.List;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.web.csrf.CsrfToken;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.util.UriComponentsBuilder;

@RestController
@RequestMapping("/api")
class WarehouseApi {
    record DemoWarehouse(Warehouses.Warehouse warehouse, List<Catalog.Product> products,
                         List<Catalog.Shelf> shelves, List<WarehouseDb.Slot> slots) {}

    private final WarehouseDb db;
    private final Catalog catalog;
    private final Accounts accounts;
    private final Stock stock;
    private final String publicUrl;
    private final Warehouses warehouses;
    private final QrCodes qrCodes;
    private final WeChatSlotCodes wechatCodes;

    WarehouseApi(WarehouseDb db, Catalog catalog, Accounts accounts, Stock stock, Warehouses warehouses, QrCodes qrCodes,
                 WeChatSlotCodes wechatCodes, @Value("${wms.public-url}") String publicUrl) {
        this.db = db;
        this.catalog = catalog;
        this.accounts = accounts;
        this.stock = stock;
        this.warehouses = warehouses;
        this.qrCodes = qrCodes;
        this.wechatCodes = wechatCodes;
        this.publicUrl = publicUrl;
        if (!publicUrl.isBlank()) {
            URI origin = URI.create(publicUrl);
            if (!List.of("http", "https").contains(origin.getScheme()) || origin.getHost() == null
                    || origin.getUserInfo() != null || origin.getRawQuery() != null || origin.getRawFragment() != null
                    || !List.of("", "/").contains(origin.getPath())) {
                throw new IllegalArgumentException("WMS_PUBLIC_URL 必须是站点根地址");
            }
        }
    }

    @GetMapping("/auth/csrf")
    CsrfToken csrf(CsrfToken token) { return token; }

    @GetMapping("/auth/me")
    Accounts.View me(@AuthenticationPrincipal Accounts.Principal user) { return user.view(); }

    @GetMapping("/auth/wechat/demo-warehouse")
    DemoWarehouse demoWarehouse() {
        // Both authenticated clients may read this fixed sample, regardless of requested warehouse.
        long id = Warehouses.DEMO_ID;
        return new DemoWarehouse(warehouses.get(id), catalog.products(id), catalog.shelves(id), db.slots(id));
    }

    @PutMapping("/auth/profile")
    Accounts.View saveProfile(@Valid @RequestBody Accounts.Profile form,
                              @AuthenticationPrincipal Accounts.Principal user) {
        return accounts.saveProfile(user.id(), form);
    }

    @GetMapping("/admin/users")
    List<Accounts.View> users() { return accounts.list(); }

    @PostMapping("/admin/users")
    Accounts.View createUser(@Valid @RequestBody Accounts.Form form, @AuthenticationPrincipal Accounts.Principal user) {
        throw ApiError.bad("新员工请先使用微信登录，系统会自动创建账号");
    }

    @PutMapping("/admin/users/{id}")
    Accounts.View updateUser(@PathVariable long id, @Valid @RequestBody Accounts.Form form,
                             @AuthenticationPrincipal Accounts.Principal user) {
        if (form.password() != null) throw ApiError.bad("账号仅支持微信登录，无需设置密码");
        return accounts.save(id, form, user.id());
    }

    @DeleteMapping("/admin/users/{id}")
    @ResponseStatus(org.springframework.http.HttpStatus.NO_CONTENT)
    void deleteUser(@PathVariable long id, @AuthenticationPrincipal Accounts.Principal user) {
        accounts.delete(id, user.id());
    }

    @GetMapping("/warehouses")
    List<Warehouses.Warehouse> warehouses(@AuthenticationPrincipal Accounts.Principal user) {
        return warehouses.list().stream().filter(w -> user.warehouseIds().contains(w.id())).toList();
    }

    @GetMapping("/admin/warehouses")
    List<Warehouses.Warehouse> allWarehouses() { return warehouses.listAll(); }

    @PostMapping("/admin/warehouses")
    Warehouses.Warehouse createWarehouse(@Valid @RequestBody Warehouses.Form form,
                                         @AuthenticationPrincipal Accounts.Principal user) {
        return warehouses.save(null, form, user.id());
    }

    @PutMapping("/admin/warehouses/{id}")
    Warehouses.Warehouse updateWarehouse(@PathVariable long id, @Valid @RequestBody Warehouses.Form form,
                                         @AuthenticationPrincipal Accounts.Principal user) {
        return warehouses.save(id, form, user.id());
    }

    @GetMapping("/products")
    List<Catalog.Product> products(@RequestParam(defaultValue="1") long warehouseId) { return catalog.products(warehouseId); }

    @PostMapping("/products")
    Catalog.Product createProduct(@RequestParam(defaultValue="1") long warehouseId, @Valid @RequestBody Catalog.ProductForm form,
                                  @AuthenticationPrincipal Accounts.Principal user) {
        requireWarehouseForm(warehouseId, form.warehouseId());
        return catalog.saveProduct(null, form, user.id());
    }

    @PutMapping("/products/{id}")
    Catalog.Product editProduct(@PathVariable long id, @RequestParam(defaultValue="1") long warehouseId, @Valid @RequestBody Catalog.ProductForm form,
                                @AuthenticationPrincipal Accounts.Principal user) {
        requireWarehouseForm(warehouseId, form.warehouseId());
        return catalog.saveProduct(id, form, user.id());
    }

    @DeleteMapping("/products/{id}")
    @ResponseStatus(org.springframework.http.HttpStatus.NO_CONTENT)
    void deleteProduct(@PathVariable long id, @RequestParam(defaultValue="1") long warehouseId,
                       @AuthenticationPrincipal Accounts.Principal user) {
        catalog.deleteProduct(id, user.id(), warehouseId);
    }

    @GetMapping("/shelves")
    List<Catalog.Shelf> shelves(@RequestParam(defaultValue="1") long warehouseId) { return catalog.shelves(warehouseId); }

    @PostMapping("/shelves")
    Catalog.Shelf createShelf(@RequestParam(defaultValue="1") long warehouseId, @Valid @RequestBody Catalog.ShelfForm form, @AuthenticationPrincipal Accounts.Principal user) {
        requireWarehouseForm(warehouseId, form.warehouseId());
        return catalog.saveShelf(null, form, user.id());
    }

    @PutMapping("/shelves/{id}")
    Catalog.Shelf editShelf(@PathVariable long id, @RequestParam(defaultValue="1") long warehouseId, @Valid @RequestBody Catalog.ShelfForm form,
                            @AuthenticationPrincipal Accounts.Principal user) {
        requireWarehouseForm(warehouseId, form.warehouseId());
        return catalog.saveShelf(id, form, user.id());
    }

    @DeleteMapping("/shelves/{id}")
    @ResponseStatus(org.springframework.http.HttpStatus.NO_CONTENT)
    void deleteShelf(@PathVariable long id, @RequestParam(defaultValue="1") long warehouseId,
                     @AuthenticationPrincipal Accounts.Principal user) {
        catalog.deleteShelf(id, user.id(), warehouseId);
    }

    private void requireWarehouseForm(long selected, Long submitted) {
        if (selected != Warehouses.id(submitted)) throw ApiError.conflict("资料不属于当前仓库，请重新选择");
    }

    @GetMapping("/slots")
    List<WarehouseDb.Slot> slots(@RequestParam(defaultValue="1") long warehouseId) { warehouses.get(warehouseId); return db.slots(warehouseId); }

    @PutMapping("/slots/{id}")
    WarehouseDb.Slot editSlot(@PathVariable long id, @RequestParam(defaultValue="1") long warehouseId, @Valid @RequestBody Catalog.SlotForm form,
                             @AuthenticationPrincipal Accounts.Principal user) {
        return catalog.saveSlot(id, form, user.id(), warehouseId);
    }

    @PutMapping("/slots/{id}/piece-count")
    WarehouseDb.Slot countPieces(@PathVariable long id, @RequestParam(defaultValue="1") long warehouseId,
                                @Valid @RequestBody Stock.CountForm form, @AuthenticationPrincipal Accounts.Principal user) {
        return stock.count(user.id(), id, form, warehouseId);
    }

    @PostMapping("/slots/{id}/unbind")
    Stock.Result unbindSlot(@PathVariable long id, @RequestParam(defaultValue="1") long warehouseId,
                            @Valid @RequestBody Stock.Unbind form, @AuthenticationPrincipal Accounts.Principal user) {
        return stock.unbind(user.id(), id, form, warehouseId);
    }

    @DeleteMapping("/slots/{id}")
    @ResponseStatus(org.springframework.http.HttpStatus.NO_CONTENT)
    void deleteSlot(@PathVariable long id, @RequestParam(defaultValue="1") long warehouseId,
                    @AuthenticationPrincipal Accounts.Principal user) {
        catalog.deleteSlot(id, user.id(), warehouseId);
    }

    @GetMapping("/slots/by-code/{code}")
    WarehouseDb.Slot byCode(@PathVariable String code, @RequestParam(defaultValue="1") long warehouseId) {
        return db.byCode(code, warehouseId);
    }

    @GetMapping("/slots/resolve/{token}")
    WarehouseDb.Slot resolve(@PathVariable UUID token, @AuthenticationPrincipal Accounts.Principal user) {
        var slot = db.resolve(token);
        db.requireWarehouseAccess(user.id(), slot.warehouseId());
        return slot;
    }

    record WeChatScan(String code) {}
    record SlotImage(byte[] png) {}

    @PostMapping("/slots/resolve/wechat")
    WarehouseDb.Slot resolveWechat(@RequestBody WeChatScan scan, @AuthenticationPrincipal Accounts.Principal user) {
        var slot = wechatCodes.resolve(scan.code());
        db.requireWarehouseAccess(user.id(), slot.warehouseId());
        return slot;
    }

    @PostMapping("/slots/{id}/qrcode")
    SlotImage wechatQr(@PathVariable long id, @AuthenticationPrincipal Accounts.Principal user) {
        db.requireWarehouseAccess(user.id(), db.slot(id).warehouseId());
        return new SlotImage(wechatCodes.image(id));
    }

    @GetMapping("/slots/{id}/qrcode")
    ResponseEntity<byte[]> qr(@PathVariable long id, HttpServletRequest request,
                              @AuthenticationPrincipal Accounts.Principal user) throws Exception {
        db.requireWarehouseAccess(user.id(), db.slot(id).warehouseId());
        var token = db.slotToken(id).toString();
        UriComponentsBuilder uri = publicUrl.isBlank()
                ? UriComponentsBuilder.newInstance().scheme(request.getScheme()).host(request.getServerName())
                    .port(request.getServerPort())
                : UriComponentsBuilder.fromUriString(publicUrl).replacePath("");
        String link = uri.pathSegment("m", "slot", token).build().toUriString();
        return ResponseEntity.ok().contentType(MediaType.IMAGE_PNG)
                .header(HttpHeaders.CONTENT_DISPOSITION, "inline; filename=\"slot-" + id + ".png\"")
                .body(qrCodes.png(link));
    }

    @PostMapping("/stock/in")
    Stock.Result in(@RequestParam(defaultValue="1") long warehouseId, @Valid @RequestBody Stock.Adjust form, @AuthenticationPrincipal Accounts.Principal user) {
        return stock.adjust(user.id(), Stock.Type.IN, form, warehouseId);
    }

    @PostMapping("/stock/out")
    Stock.Result out(@RequestParam(defaultValue="1") long warehouseId, @Valid @RequestBody Stock.Adjust form, @AuthenticationPrincipal Accounts.Principal user) {
        return stock.adjust(user.id(), Stock.Type.OUT, form, warehouseId);
    }

    @PostMapping("/stock/transfer")
    Stock.Result move(@RequestParam(defaultValue="1") long warehouseId, @Valid @RequestBody Stock.Transfer form, @AuthenticationPrincipal Accounts.Principal user) {
        return stock.transfer(user.id(), form, warehouseId);
    }
}
