package au.com.iag.core.nrma.models;

import com.adobe.acs.commons.mcp.ProcessDefinitionFactory;
import org.osgi.service.component.annotations.Component;

@Component(service = ProcessDefinitionFactory.class, immediate = true)
public class ComponentUsageProcessFactory extends ProcessDefinitionFactory<ComponentUsageProcess> {

    @Override
    public String getName() {
        return "Component Usage Report Sample";
    }

    @Override
    protected ComponentUsageProcess createProcessDefinitionInstance() {
        return new ComponentUsageProcess();
    }
}
