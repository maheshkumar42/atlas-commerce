package com.atlascommerce.catalog.internal.application;

import com.atlascommerce.catalog.internal.domain.Category;
import com.atlascommerce.catalog.internal.persistence.CategoryRepository;
import com.atlascommerce.platform.AuditLog;
import com.atlascommerce.platform.ConflictException;
import com.atlascommerce.platform.Constraints;
import com.atlascommerce.platform.NotFoundException;
import com.atlascommerce.platform.Versions;
import java.util.List;
import java.util.UUID;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.data.domain.Sort;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
@Transactional(readOnly = true)
public class CategoryService {

  private final CategoryRepository categories;
  private final AuditLog audit;

  CategoryService(CategoryRepository categories, AuditLog audit) {
    this.categories = categories;
    this.audit = audit;
  }

  public List<CategoryView> findAll() {
    return categories.findAll(Sort.by("name")).stream().map(CategoryView::of).toList();
  }

  public CategoryView get(UUID id) {
    return CategoryView.of(find(id));
  }

  @Transactional
  public CategoryView create(String name) {
    return save(new Category(name), "category.created");
  }

  @Transactional
  public CategoryView rename(UUID id, String name, long expectedVersion) {
    Category category = find(id);
    Versions.requireMatch(category, expectedVersion);
    category.rename(name);
    return save(category, "category.renamed");
  }

  private Category find(UUID id) {
    return categories
        .findById(id)
        .orElseThrow(() -> new NotFoundException("Category " + id + " does not exist."));
  }

  private CategoryView save(Category category, String action) {
    try {
      CategoryView view = CategoryView.of(categories.saveAndFlush(category));
      audit.record(action, view.id(), "Name: " + view.name());
      return view;
    } catch (DataIntegrityViolationException e) {
      if (Constraints.isViolated("uk_category_name", e)) {
        throw new ConflictException("A category with this name already exists.");
      }
      throw e;
    }
  }
}
