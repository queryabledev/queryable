package example;

import io.quarkus.hibernate.orm.panache.PanacheEntityBase;
import it.ness.queryable.annotations.QRs;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.Id;
import org.hibernate.annotations.Filter;
import org.hibernate.annotations.FilterDef;
import org.hibernate.annotations.ParamDef;

@Entity
@QRs("/filtered-customers")
@FilterDef(name = "FilteredCustomer.group", parameters = @ParamDef(name = "groupName", type = String.class))
@Filter(name = "FilteredCustomer.group", condition = "groupName = :groupName")
@FilterDef(name = "FilteredCustomer.groupExcept", parameters = {
        @ParamDef(name = "groupName", type = String.class),
        @ParamDef(name = "excluded", type = String.class)})
@Filter(name = "FilteredCustomer.groupExcept", condition = "groupName = :groupName and name <> :excluded")
public class FilteredCustomer extends PanacheEntityBase {
    @Id @GeneratedValue public Long id;
    public String groupName;
    public String name;
}
