package au.com.iag.core.nrma.models;

import com.adobe.acs.commons.mcp.ProcessDefinitionFactory;
import org.osgi.service.component.annotations.Component;

@Component(service = ProcessDefinitionFactory.class, immediate = true)
public class MCPProcessFactory extends ProcessDefinitionFactory<MCPProcess> {


    @Override
    public String getName() {
        return "  Asset Reference Report";
    }
    @Override
    protected MCPProcess createProcessDefinitionInstance() {
        return new MCPProcess();
    }
}
