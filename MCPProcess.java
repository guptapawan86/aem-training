package au.com.iag.core.nrma.models;

import com.adobe.acs.commons.fam.ActionManager;
import com.adobe.acs.commons.mcp.ProcessDefinition;
import com.adobe.acs.commons.mcp.ProcessInstance;
import com.adobe.acs.commons.mcp.form.FormField;
import com.adobe.acs.commons.mcp.form.PathfieldComponent;
import com.adobe.acs.commons.mcp.model.GenericReport;
import com.day.cq.search.QueryBuilder;
import com.day.cq.tagging.Tag;
import com.day.cq.tagging.TagManager;
import com.day.cq.wcm.commons.ReferenceSearch;
import com.drew.lang.annotations.NotNull;
import org.apache.commons.lang.StringUtils;
import org.apache.sling.api.resource.LoginException;
import org.apache.sling.api.resource.PersistenceException;
import org.apache.sling.api.resource.Resource;
import org.apache.sling.api.resource.ResourceResolver;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import javax.jcr.RepositoryException;
import javax.jcr.query.Query;
import java.text.SimpleDateFormat;
import java.util.*;
import javax.jcr.*;

public class MCPProcess extends ProcessDefinition {
    private final Logger log = LoggerFactory.getLogger(this.getClass());

    private static final String REPORT_SAVE_PATH = "/jcr:content/report";
    private final List<EnumMap<ReportColumns, Object>> reportRows = new ArrayList<>();

    private static final String in_path_no_backslash = "/content/dam";

    private static final String in_author_domain_no_backslash = "https://author.prod.aemauthor.digitalcms.syd.c1.test.com";
    private static final String in_asset_full_qualified_url_prefix_no_backslash = in_author_domain_no_backslash+"/assetdetails.html";


    private static final String in_page_full_qualified_url_prefix_no_backslash = in_author_domain_no_backslash+"/editor.html";
    GenericReport genericReport = new GenericReport();

    QueryBuilder queryBuilderService;


    @FormField(name="DAM Path",
            description="DAM Path for search results",
            hint="/content/dam",
            component = PathfieldComponent.FolderSelectComponent.class,
            options={"default=/content/dam"})
    public String contentPath ;

    public MCPProcess() {
    }

    @Override
    public void buildProcess(ProcessInstance instance, ResourceResolver rr) throws RepositoryException, LoginException {
        genericReport.setName("Macquarie Asset Reference Report");
        instance.defineCriticalAction("Running Asset Reference Report", rr, this::collectReference);
        instance.getInfo().setDescription("Executing Asset Reference Report Process");
    }

    protected void collectReference(ActionManager manager) {
        manager.deferredWithResolver(this::collectReferences);
    }

    private void collectReferences(ResourceResolver resourceResolver) throws Exception {
        log.info(" macquarie : contentPath >> ", contentPath);
        Iterator<Resource> resourceResults = buildSQLQueryAndFetchResults(resourceResolver, contentPath);
        log.info(" macquarie : resourceResults >> ", resourceResults);
        while(resourceResults.hasNext())
        {
            Resource rs = resourceResults.next();
            log.info("paawan resource path is"+ rs.getPath());
            String macquarieText = rs.getPath();

              String nodeToWork = StringUtils.substringBefore(rs.getPath(), "/jcr:content");
              Node jcrNode = resourceResolver.getResource(nodeToWork+"/jcr:content").adaptTo(Node.class);
              String publishedStatus = getPublishStatus(jcrNode);
            log.info(" macquarie : publishedStatus  : "+ publishedStatus);
            log.info(" macquarie : nodeToWork  : "+ nodeToWork);
            Collection<ReferenceSearch.Info> refs = new ReferenceSearch().search(resourceResolver, nodeToWork).values();
            log.info(" macquarie : length : " +refs.size());
            for (ReferenceSearch.Info info : refs) {
                String refPath = info.getPage().getPath();
                EnumMap<ReportColumns, Object> row = new EnumMap<>(ReportColumns.class);
                row.put(ReportColumns.AssetPath, in_asset_full_qualified_url_prefix_no_backslash+nodeToWork);
                row.put(ReportColumns.AssetType, StringUtils.substringAfterLast(nodeToWork, "."));
                row.put(ReportColumns.DateModified, getFormattedDate(getSinglePropertyDateOrNull(jcrNode, "jcr:lastModified")));
                row.put(ReportColumns.ModifiedByName, getModifiedBy(jcrNode));
                row.put(ReportColumns.DatePublished, StringUtils.equals(publishedStatus, "Published") ?
                        getFormattedDate(getSinglePropertyDateOrNull(jcrNode,"cq:lastReplicated")) : "N/A") ;
                row.put(ReportColumns.PublishedStatus, publishedStatus);
                row.put(ReportColumns.PublishedByName, getPublishedBy(jcrNode));
                row.put(ReportColumns.PagePath, in_page_full_qualified_url_prefix_no_backslash+refPath+".html");
                row.put(ReportColumns.PageTitle, info.getPage().getTitle());
                row.put(ReportColumns.Tags, getTags(jcrNode,resourceResolver));
                record(row);
            }


        }

    }

    private @NotNull Iterator<Resource> buildSQLQueryAndFetchResults(ResourceResolver resolver, String contentPath) {
        String querySt = "/jcr:root"+contentPath+"//*[jcr:contains(@dc:format, 'application/pdf') or jcr:contains(@dc:format, 'application/vnd') or jcr:contains(@dc:format, 'application/msword')]";
        log.info(" macquarie : querySt : "+ querySt);
        log.info("pawan resolve obhect",resolver);
        return resolver.findResources(querySt, Query.XPATH);
    }

    private String getFormattedDate(Calendar date) throws Exception {
        SimpleDateFormat fmt = new SimpleDateFormat("dd/MMM/yyyy HH:mm");
        fmt.setCalendar(date);
        String dateFormatted = fmt.format(date.getTime());
        return dateFormatted;
    }

    String getPublishedBy(Node node) throws Exception {
        String propValue = getSinglePropertyOrNull(node, "cq:lastReplicatedBy");
        return StringUtils.isNotEmpty(propValue) ? propValue : "Not publised by anyone";
    }

    String getModifiedBy(Node node) throws Exception {
        String propValue = getSinglePropertyOrNull(node, "jcr:lastModifiedBy");
        return StringUtils.isNotEmpty(propValue) ? propValue : "Not modified by anyone";
    }

    private String getPublishStatus(Node node) throws Exception {
        String publishedStatus = "Never Published";
        String prop = getSinglePropertyOrNull(node, "cq:lastReplicationAction");
        if(StringUtils.equals(prop, "Activate")) {
            publishedStatus = "Published";
        } else if(StringUtils.equals(prop, "Deactivate")) {
            publishedStatus = "Unpublished";
        }
        return publishedStatus;
    }

    private String getTags(Node node, ResourceResolver resourceResolver)  throws  RepositoryException{
        Resource resource = resourceResolver.getResource(node.getPath()+"/metadata");
        TagManager tagManager = resourceResolver.adaptTo(TagManager.class);
        Tag[] tags = tagManager.getTags(resource);
        StringBuilder str = new StringBuilder("");
        for(Tag tag: tags) {
            str.append(tag.getTitle()).append(",");
        }
        return str.toString();
    }

    private String getSinglePropertyOrNull(Node node, String property) throws Exception { // not to be used for multi valued property
        return node.hasProperty(property) ? node.getProperty(property).getValue().getString() : null;
    }

    private Calendar getSinglePropertyDateOrNull(Node node, String property) throws Exception { // not to be used for multi valued property
        return node.hasProperty(property) ? node.getProperty(property).getValue().getDate() : null;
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
        AssetPath, AssetType,DateModified,ModifiedByName,DatePublished,PublishedStatus,PublishedByName,PagePath,PageTitle,Tags
    }
}