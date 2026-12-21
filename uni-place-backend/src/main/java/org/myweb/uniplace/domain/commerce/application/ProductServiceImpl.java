package org.myweb.uniplace.domain.commerce.application;

import lombok.RequiredArgsConstructor;
import org.myweb.uniplace.domain.commerce.api.dto.request.ProductCreateRequest;
import org.myweb.uniplace.domain.commerce.api.dto.request.ProductUpdateRequest;
import org.myweb.uniplace.domain.commerce.api.dto.response.ProductBuildingStockResponse;
import org.myweb.uniplace.domain.commerce.api.dto.response.ProductResponse;
import org.myweb.uniplace.domain.commerce.api.dto.response.ProductWithBuildingStockResponse;
import org.myweb.uniplace.domain.commerce.domain.entity.Product;
import org.myweb.uniplace.domain.commerce.domain.entity.ProductBuildingStock;
import org.myweb.uniplace.domain.commerce.domain.enums.ProductStatus;
import org.myweb.uniplace.domain.commerce.repository.ProductBuildingStockRepository;
import org.myweb.uniplace.domain.commerce.repository.ProductRepository;
import org.myweb.uniplace.domain.property.repository.BuildingRepository;
import org.myweb.uniplace.global.exception.BusinessException;
import org.myweb.uniplace.global.exception.ErrorCode;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

@Service
@RequiredArgsConstructor
public class ProductServiceImpl implements ProductService {

    private final ProductRepository productRepository;
    private final ProductBuildingStockRepository buildingStockRepository;
    private final BuildingRepository buildingRepository;

    // ── 기본 상품 조회 ────────────────────────────────────────────────────────

    @Override
    @Transactional(readOnly = true)
    public List<Product> getAllOnSaleProducts() {
        return productRepository.findByProdSt(ProductStatus.on_sale);
    }

    @Override
    @Transactional(readOnly = true)
    public List<ProductWithBuildingStockResponse> getAllOnSaleProductsWithBuildingStocks() {
        return withBuildingStock(getAllOnSaleProducts());
    }

    @Override
    @Transactional(readOnly = true)
    public List<ProductWithBuildingStockResponse> getAllProductsWithBuildingStocks() {
        return withBuildingStock(productRepository.findAll());
    }

    private List<ProductWithBuildingStockResponse> withBuildingStock(List<Product> products) {
        if (products.isEmpty()) return List.of();
        var ids = products.stream().map(Product::getProdId).toList();
        Map<Integer, List<ProductBuildingStock>> stockMap = buildingStockRepository.findByProdIdIn(ids)
                .stream().collect(Collectors.groupingBy(ProductBuildingStock::getProdId));
        return products.stream()
                .map(p -> new ProductWithBuildingStockResponse(p, stockMap.getOrDefault(p.getProdId(), List.of())))
                .toList();
    }

    // ── CRUD ─────────────────────────────────────────────────────────────────

    @Override
    @Transactional
    public Product createProduct(ProductCreateRequest request) {
        Product product = new Product();
        product.setProdNm(request.getProdNm());
        product.setProdPrice(request.getProdPrice());
        product.setProdStock(request.getProdStock());
        product.setCode(request.getCode());
        product.setProdDesc(request.getProdDesc());
        product.setAffiliateId(request.getAffiliateId());
        return productRepository.save(product);
    }

    @Override
    @Transactional
    public void updateProduct(Integer prodId, ProductUpdateRequest request) {
        Product product = productRepository.findById(prodId)
                .orElseThrow(() -> new BusinessException(ErrorCode.PRODUCT_NOT_FOUND));
        product.setProdNm(request.getProdNm());
        product.setProdPrice(request.getProdPrice());
        product.setProdStock(request.getProdStock());
        product.setCode(request.getCode());
        product.setProdDesc(request.getProdDesc());
        product.setAffiliateId(request.getAffiliateId());
        productRepository.save(product);
    }

    @Override
    @Transactional
    public void changeStatus(Integer prodId, ProductStatus status) {
        Product product = productRepository.findById(prodId)
                .orElseThrow(() -> new BusinessException(ErrorCode.PRODUCT_NOT_FOUND));
        product.setProdSt(status);
        productRepository.save(product);
    }

    @Override
    @Transactional
    public void deleteProduct(Integer prodId) {
        productRepository.deleteById(prodId);
    }

    @Override
    @Transactional(readOnly = true)
    public ProductResponse getProduct(Integer prodId) {
        Product product = productRepository.findById(prodId)
                .orElseThrow(() -> new BusinessException(ErrorCode.PRODUCT_NOT_FOUND));
        return new ProductResponse(product);
    }

    // ── 빌딩별 재고 관리 ─────────────────────────────────────────────────────

    @Override
    @Transactional(readOnly = true)
    public List<ProductBuildingStockResponse> getBuildingStocks(Integer prodId) {
        return buildingStockRepository.findByProdId(prodId).stream()
                .map(ProductBuildingStockResponse::new)
                .toList();
    }

    @Override
    @Transactional(readOnly = true)
    public ProductBuildingStockResponse getBuildingStock(Integer prodId, Integer buildingId) {
        return buildingStockRepository.findByProdIdAndBuildingId(prodId, buildingId)
                .map(ProductBuildingStockResponse::new)
                .orElseThrow(() -> new BusinessException(ErrorCode.PRODUCT_NOT_FOUND));
    }

    @Override
    @Transactional
    public ProductBuildingStockResponse upsertBuildingStock(Integer prodId, Integer buildingId, int stock,
                                                            Integer expectedStock, boolean expectMissing) {
        if (stock < 0 || (expectedStock != null && (expectedStock < 0 || expectMissing))) {
            throw new BusinessException(ErrorCode.BAD_REQUEST);
        }
        // Match checkout's product-then-stock lock order, even for the first row in a building.
        productRepository.findByIdWithLock(prodId)
                .orElseThrow(() -> new BusinessException(ErrorCode.PRODUCT_NOT_FOUND));
        buildingRepository.findByBuildingIdAndDeleteYn(buildingId, "N")
                .orElseThrow(() -> new BusinessException(ErrorCode.BUILDING_NOT_FOUND));
        var current = buildingStockRepository.findByProdIdAndBuildingIdWithLock(prodId, buildingId);
        if ((expectMissing && current.isPresent())
                || (expectedStock != null && !expectedStock.equals(current.map(ProductBuildingStock::getStock).orElse(null)))) {
            throw new BusinessException(ErrorCode.STOCK_CHANGED);
        }

        var row = current.orElseGet(() -> ProductBuildingStock.builder().prodId(prodId).buildingId(buildingId).build());
        row.setStock(stock);
        return new ProductBuildingStockResponse(buildingStockRepository.save(row));
    }

    @Override
    @Transactional
    public ProductBuildingStock decreaseBuildingStock(Integer prodId, Integer buildingId, int quantity) {
        ProductBuildingStock stock = buildingStockRepository
                .findByProdIdAndBuildingIdWithLock(prodId, buildingId)
                .orElseThrow(() -> new BusinessException(ErrorCode.PRODUCT_OUT_OF_STOCK));
        stock.decreaseStock(quantity);
        return stock;
    }

    @Override
    @Transactional
    public void restoreBuildingStock(Integer prodId, Integer buildingId, int quantity) {
        buildingStockRepository
                .findByProdIdAndBuildingIdWithLock(prodId, buildingId)
                .ifPresent(s -> s.restoreStock(quantity));
    }
}
