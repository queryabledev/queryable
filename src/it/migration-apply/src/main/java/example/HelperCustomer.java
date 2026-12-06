package example;

import io.quarkus.hibernate.orm.panache.PanacheEntityBase;
import it.ness.queryable.annotations.QRs;
import it.ness.queryable.annotations.Q;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.Id;
import java.time.LocalDate;
import org.hibernate.annotations.Filter;
import org.hibernate.annotations.FilterDef;
import org.hibernate.annotations.ParamDef;

@Entity
@QRs("/helper-customers")
@FilterDef(name = "HelperCustomer.obj.name", parameters = @ParamDef(name = "name", type = String.class))
@Filter(name = "HelperCustomer.obj.name", condition = "name = :name")
@FilterDef(name = "HelperCustomer.name", parameters = @ParamDef(name = "name", type = String.class))
@Filter(name = "HelperCustomer.name", condition = "name = :name")
@FilterDef(name = "HelperCustomer.window", parameters = {
        @ParamDef(name = "number", type = Long.class), @ParamDef(name = "at", type = LocalDate.class)})
@Filter(name = "HelperCustomer.window", condition = "number = :number and valid_from <= :at")
@FilterDef(name = "HelperCustomer.age", parameters = @ParamDef(name = "age", type = Integer.class))
@Filter(name = "HelperCustomer.age", condition = "age = :age")
@FilterDef(name = "HelperCustomer.mode", parameters = @ParamDef(name = "mode", type = String.class))
@Filter(name = "HelperCustomer.mode", condition = "mode = :mode")
@FilterDef(name = "HelperCustomer.kind", parameters = @ParamDef(name = "kind", type = String.class))
@Filter(name = "HelperCustomer.kind", condition = "kind = :kind")
@FilterDef(name = "HelperCustomer.contract", parameters = {
        @ParamDef(name = "mode", type = String.class), @ParamDef(name = "kind", type = String.class)})
@Filter(name = "HelperCustomer.contract", condition = "mode = :mode and kind = :kind")
public class HelperCustomer extends PanacheEntityBase {
    @Id @GeneratedValue public Long id;
    @Q public String name;
    public Long number;
    public Integer age;
    @Column(name = "valid_from") public LocalDate validFrom;
    public String mode;
    public String kind;
}
