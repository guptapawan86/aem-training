package au.com.iag.core.nrma.models;

import com.adobe.acs.commons.fam.ActionManager;
import com.adobe.acs.commons.mcp.ProcessDefinition;
import com.adobe.acs.commons.mcp.ProcessInstance;
import com.adobe.acs.commons.mcp.form.FormField;
import com.adobe.acs.commons.mcp.model.GenericReport;
import com.day.cq.search.PredicateGroup;
import com.day.cq.search.Query;
import com.day.cq.search.QueryBuilder;
import com.day.cq.search.result.SearchResult;
import com.day.cq.search.result.Hit;
import com.day.cq.wcm.api.Page;
import com.day.cq.wcm.api.PageManager;
import org.apache.commons.lang.StringUtils;
import org.apache.sling.api.resource.LoginException;
import org.apache.sling.api.resource.PersistenceException;
import org.apache.sling.api.resource.Resource;
import org.apache.sling.api.resource.ResourceResolver;
import org.apache.sling.api.resource.ValueMap;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import javax.jcr.RepositoryException;
import javax.jcr.Session;
import java.util.*;
import java.util.stream.Collectors;

/**
 * MCP Process that analyzes component usage across selected content paths.
 * For each path (or multiple paths), finds all pages and reports every component
 * used in those pages by sling:resourceType, with usage count and 1-2 reference page links.
 */
public class ComponentUsageProcess extends ProcessDefinition {
    private final Logger log = LoggerFactory.getLogger(this.getClass());

    private static final String REPORT_SAVE_PATH = "/jcr:content/report";
    private static final int MAX_REFERENCE_PAGES = 2;
    private static final String SLING_RESOURCE_TYPE = "sling:resourceType";
    /** Optional: set to author base URL (e.g. https://author.example.com) to output full editor links; otherwise page paths are stored. */
    private static final String AUTHOR_EDITOR_URL_PREFIX = ""; // e.g. "https://author.example.com/editor.html"

    private final List<EnumMap<ReportColumns, Object>> reportRows = new ArrayList<>();
    private GenericReport genericReport = new GenericReport();

    @FormField(
            name = "Content Paths",
            description = "One or more content paths to analyze (e.g. page roots). Enter one path per line or comma-separated. You can use the folder picker for one path, or type/paste multiple paths.",
            hint = "/content/wknd/us/en, /content/sateventlearningprogram/us/en",
            options = {"default=/content"})
    public String contentPaths;

    public ComponentUsageProcess() {
    }

    @Override
    public void buildProcess(ProcessInstance instance, ResourceResolver rr) throws RepositoryException, LoginException {
        genericReport.setName("Component Usage Report");
        instance.defineCriticalAction("Running Component Usage Report", rr, this::collectComponentUsage);
        instance.getInfo().setDescription("Analyzes component usage (by sling:resourceType) across selected paths and outputs component name, usage count, and reference page links.");
    }

    protected void collectComponentUsage(ActionManager manager) {
        manager.deferredWithResolver(this::collectComponentUsageData);
    }

    private List<String> parsePaths(String contentPathsInput) {
        if (StringUtils.isBlank(contentPathsInput)) {
            return Collections.emptyList();
        }
        return Arrays.stream(contentPathsInput.split("[,\n]"))
                .map(String::trim)
                .filter(StringUtils::isNotBlank)
                .distinct()
                .collect(Collectors.toList());
    }

    private void collectComponentUsageData(ResourceResolver resourceResolver) throws Exception {
        List<String> paths = parsePaths(contentPaths);
        if (paths.isEmpty()) {
            log.warn("ComponentUsageProcess: No valid paths provided.");
            throw new IllegalArgumentException("At least one content path is required.");
        }

        log.info("ComponentUsageProcess: Analyzing paths: {}", paths);

        // Aggregate: component name -> (count, list of page paths for reference)
        Map<String, ComponentUsageData> componentToUsage = new LinkedHashMap<>();

        QueryBuilder queryBuilder = resourceResolver.adaptTo(QueryBuilder.class);
        Session session = resourceResolver.adaptTo(Session.class);
        PageManager pageManager = resourceResolver.adaptTo(PageManager.class);

        if (queryBuilder == null || session == null || pageManager == null) {
            throw new IllegalStateException("Required services (QueryBuilder, Session, PageManager) are not available.");
        }

        for (String basePath : paths) {
            List<Resource> pageResources = findPagesUnderPath(resourceResolver, queryBuilder, session, basePath);
            for (Resource pageResource : pageResources) {
                Page page = pageManager.getContainingPage(pageResource);
                if (page == null) {
                    continue;
                }
                String pagePath = page.getPath();
                Resource contentResource = page.getContentResource();
                if (contentResource == null) {
                    continue;
                }
                collectComponentsFromResource(contentResource, pagePath, componentToUsage);
            }
        }

        // Build report rows: ComponentName, TimesUsed, ReferencePage1, ReferencePage2
        String linkPrefix = StringUtils.isNotBlank(AUTHOR_EDITOR_URL_PREFIX) ? AUTHOR_EDITOR_URL_PREFIX.endsWith("/") ? AUTHOR_EDITOR_URL_PREFIX : AUTHOR_EDITOR_URL_PREFIX + "/" : null;
        for (Map.Entry<String, ComponentUsageData> entry : componentToUsage.entrySet()) {
            String componentName = entry.getKey();
            ComponentUsageData data = entry.getValue();
            EnumMap<ReportColumns, Object> row = new EnumMap<>(ReportColumns.class);
            row.put(ReportColumns.ComponentName, componentName);
            row.put(ReportColumns.TimesUsed, data.count);
            row.put(ReportColumns.ReferencePage1, formatPageRef(data.referencePages.size() > 0 ? data.referencePages.get(0) : null, linkPrefix));
            row.put(ReportColumns.ReferencePage2, formatPageRef(data.referencePages.size() > 1 ? data.referencePages.get(1) : null, linkPrefix));
            record(row);
        }
    }

    private List<Resource> findPagesUnderPath(ResourceResolver resourceResolver, QueryBuilder queryBuilder, Session session, String basePath) throws RepositoryException {
        Map<String, String> predicateMap = new HashMap<>();
        predicateMap.put("path", basePath);
        predicateMap.put("type", "cq:Page");
        predicateMap.put("p.limit", "10000");

        Query query = queryBuilder.createQuery(PredicateGroup.create(predicateMap), session);
        SearchResult result = query.getResult();
        List<Resource> list = new ArrayList<>();
        for (Hit hit : result.getHits()) {
            try {
                Resource r = resourceResolver.getResource(hit.getPath());
                if (r != null) {
                    list.add(r);
                }
            } catch (Exception e) {
                log.warn("Could not resolve resource for hit: {}", hit.getPath(), e);
            }
        }
        return list;
    }

    /**
     * Recursively collects sling:resourceType from a resource and its descendants,
     * and aggregates count + up to 2 reference page paths per component.
     */
    private void collectComponentsFromResource(Resource resource, String pagePath, Map<String, ComponentUsageData> componentToUsage) {
        if (resource == null) {
            return;
        }
        ValueMap vm = resource.getValueMap();
        String resourceType = vm.get(SLING_RESOURCE_TYPE, String.class);
        if (StringUtils.isNotBlank(resourceType)) {
            componentToUsage
                    .computeIfAbsent(resourceType, k -> new ComponentUsageData())
                    .addUsage(pagePath);
        }
        for (Resource child : resource.getChildren()) {
            collectComponentsFromResource(child, pagePath, componentToUsage);
        }
    }

    private static String formatPageRef(String pagePath, String linkPrefix) {
        if (StringUtils.isBlank(pagePath)) {
            return "";
        }
        if (StringUtils.isNotBlank(linkPrefix)) {
            return linkPrefix + pagePath + ".html";
        }
        return pagePath;
    }

    protected void record(EnumMap<ReportColumns, Object> row) {
        reportRows.add(row);
    }

    @Override
    public void storeReport(ProcessInstance instance, ResourceResolver rr) throws RepositoryException, PersistenceException {
        genericReport.setRows(reportRows, ReportColumns.class);
        genericReport.persist(rr, instance.getPath() + REPORT_SAVE_PATH);
    }

    @Override
    public void init() throws RepositoryException {
    }

    public enum ReportColumns {
        ComponentName, TimesUsed, ReferencePage1, ReferencePage2
    }

    private static final class ComponentUsageData {
        int count = 0;
        final List<String> referencePages = new ArrayList<>(MAX_REFERENCE_PAGES + 1);

        void addUsage(String pagePath) {
            count++;
            if (referencePages.size() < MAX_REFERENCE_PAGES && !referencePages.contains(pagePath)) {
                referencePages.add(pagePath);
            }
        }
    }
}
