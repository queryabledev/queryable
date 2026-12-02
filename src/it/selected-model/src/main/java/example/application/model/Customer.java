package example.application.model;

import it.ness.queryable.annotations.Q;
import it.ness.queryable.annotations.QRs;

@QRs("CUSTOMER_PATH")
public class Customer extends PanacheEntityBase {
    @Q public String name;
}
