package com.onlineshopping.product.service;

import java.math.BigDecimal;
import java.util.Locale;
import java.util.Set;
import java.util.UUID;

import com.onlineshopping.product.dto.CategoryRequest;
import com.onlineshopping.product.dto.CategoryResponse;
import com.onlineshopping.product.dto.PageResponse;
import com.onlineshopping.product.dto.ProductRequest;
import com.onlineshopping.product.dto.ProductResponse;
import com.onlineshopping.product.entity.Category;
import com.onlineshopping.product.entity.Product;
import com.onlineshopping.product.mapper.ProductMapper;
import com.onlineshopping.product.repository.CategoryRepository;
import com.onlineshopping.product.repository.ProductRepository;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Sort;
import org.springframework.data.jpa.domain.Specification;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

@Service
@Transactional(readOnly = true)
public class CatalogService {
    private static final int MAX_PAGE_SIZE = 100;
    private static final Set<String> PRODUCT_SORTS = Set.of("name", "price", "createdAt", "updatedAt");
    private static final Set<String> CATEGORY_SORTS = Set.of("name");

    private final ProductRepository products;
    private final CategoryRepository categories;
    private final ProductMapper mapper;

    public CatalogService(ProductRepository products, CategoryRepository categories, ProductMapper mapper) {
        this.products = products;
        this.categories = categories;
        this.mapper = mapper;
    }

    public PageResponse<ProductResponse> findProducts(String search, UUID categoryId, BigDecimal minPrice,
            BigDecimal maxPrice, Boolean active, Pageable pageable) {
        if (minPrice != null && minPrice.signum() < 0 || maxPrice != null && maxPrice.signum() < 0) {
            throw badRequest("Price filters cannot be negative");
        }
        if (minPrice != null && maxPrice != null && minPrice.compareTo(maxPrice) > 0) {
            throw badRequest("Minimum price cannot exceed maximum price");
        }
        Specification<Product> specification = (root, query, builder) -> {
            var predicates = builder.conjunction();
            if (hasText(search)) {
                String pattern = pattern(search);
                predicates = builder.and(predicates, builder.or(
                        builder.like(builder.lower(root.get("name")), pattern, '\\'),
                        builder.like(builder.lower(root.get("description")), pattern, '\\')));
            }
            if (categoryId != null) {
                predicates = builder.and(predicates, builder.equal(root.get("category").get("id"), categoryId));
            }
            if (minPrice != null) {
                predicates = builder.and(predicates, builder.greaterThanOrEqualTo(root.get("price"), minPrice));
            }
            if (maxPrice != null) {
                predicates = builder.and(predicates, builder.lessThanOrEqualTo(root.get("price"), maxPrice));
            }
            if (active != null) {
                predicates = builder.and(predicates, builder.equal(root.get("active"), active));
            }
            return predicates;
        };
        Page<ProductResponse> result = products.findAll(specification, page(pageable, PRODUCT_SORTS))
                .map(mapper::toResponse);
        return PageResponse.from(result);
    }

    public ProductResponse getProduct(UUID id) {
        return mapper.toResponse(findProduct(id));
    }

    @Transactional
    public ProductResponse createProduct(ProductRequest request) {
        String sku = request.sku().strip();
        if (products.existsBySkuIgnoreCase(sku)) {
            throw conflict("SKU already exists");
        }
        Category category = findCategory(request.categoryId());
        Product product = new Product(sku, request.name().strip(), clean(request.description()), request.price(),
                request.active() == null || request.active(), category);
        try {
            return mapper.toResponse(products.saveAndFlush(product));
        } catch (DataIntegrityViolationException exception) {
            throw conflict("SKU already exists");
        }
    }

    @Transactional
    public ProductResponse updateProduct(UUID id, ProductRequest request) {
        Product product = findProduct(id);
        String sku = request.sku().strip();
        if (products.existsBySkuIgnoreCaseAndIdNot(sku, id)) {
            throw conflict("SKU already exists");
        }
        product.update(sku, request.name().strip(), clean(request.description()), request.price(),
                request.active() == null ? product.isActive() : request.active(), findCategory(request.categoryId()));
        try {
            return mapper.toResponse(products.saveAndFlush(product));
        } catch (DataIntegrityViolationException exception) {
            throw conflict("SKU already exists");
        }
    }

    @Transactional
    public void deleteProduct(UUID id) {
        products.delete(findProduct(id));
    }

    public PageResponse<CategoryResponse> findCategories(String search, Pageable pageable) {
        Specification<Category> specification = (root, query, builder) -> hasText(search)
                ? builder.like(builder.lower(root.get("name")), pattern(search), '\\')
                : builder.conjunction();
        return PageResponse.from(categories.findAll(specification, page(pageable, CATEGORY_SORTS))
                .map(mapper::toResponse));
    }

    public CategoryResponse getCategory(UUID id) {
        return mapper.toResponse(findCategory(id));
    }

    @Transactional
    public CategoryResponse createCategory(CategoryRequest request) {
        String name = request.name().strip();
        if (categories.existsByNameIgnoreCase(name)) {
            throw conflict("Category name already exists");
        }
        try {
            return mapper.toResponse(categories.saveAndFlush(new Category(name, clean(request.description()))));
        } catch (DataIntegrityViolationException exception) {
            throw conflict("Category name already exists");
        }
    }

    @Transactional
    public CategoryResponse updateCategory(UUID id, CategoryRequest request) {
        Category category = findCategory(id);
        String name = request.name().strip();
        if (categories.existsByNameIgnoreCaseAndIdNot(name, id)) {
            throw conflict("Category name already exists");
        }
        category.update(name, clean(request.description()));
        try {
            return mapper.toResponse(categories.saveAndFlush(category));
        } catch (DataIntegrityViolationException exception) {
            throw conflict("Category name already exists");
        }
    }

    @Transactional
    public void deleteCategory(UUID id) {
        Category category = findCategory(id);
        if (products.existsByCategoryId(id)) {
            throw conflict("Category contains products");
        }
        categories.delete(category);
    }

    private Product findProduct(UUID id) {
        return products.findById(id).orElseThrow(() -> notFound("Product not found"));
    }

    private Category findCategory(UUID id) {
        return categories.findById(id).orElseThrow(() -> notFound("Category not found"));
    }

    private static Pageable page(Pageable pageable, Set<String> allowedSorts) {
        Sort sort = pageable.getSort();
        if (sort.isUnsorted()) {
            sort = Sort.by("name").ascending();
        } else if (sort.stream().anyMatch(order -> !allowedSorts.contains(order.getProperty()))) {
            throw badRequest("Unsupported sort field");
        }
        return PageRequest.of(pageable.getPageNumber(), Math.min(pageable.getPageSize(), MAX_PAGE_SIZE), sort);
    }

    private static String pattern(String value) {
        return "%" + value.strip().toLowerCase(Locale.ROOT)
                .replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_") + "%";
    }

    private static boolean hasText(String value) {
        return value != null && !value.isBlank();
    }

    private static String clean(String value) {
        return value == null || value.isBlank() ? null : value.strip();
    }

    private static ResponseStatusException badRequest(String message) {
        return new ResponseStatusException(HttpStatus.BAD_REQUEST, message);
    }

    private static ResponseStatusException conflict(String message) {
        return new ResponseStatusException(HttpStatus.CONFLICT, message);
    }

    private static ResponseStatusException notFound(String message) {
        return new ResponseStatusException(HttpStatus.NOT_FOUND, message);
    }
}
