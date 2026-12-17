-- Only used by --room-service on the disposable database after booking-tenants.sql.
INSERT INTO payment(payment_id,user_id,service_goods_id,target_type,target_id,total_price,captured_price,
                    provider,merchant_uid,payment_st)
VALUES (976891,'booking-cart',1,'order',976891,10500,10500,'fixture','booking-cart-paid','paid'),
       (976892,'booking-a',1,'order',976892,31500,31500,'fixture','booking-a-paid','paid');
INSERT INTO orders(order_id,user_id,order_st,total_price,payment_id)
VALUES (976891,'booking-cart','paid',10500,976891),(976892,'booking-a','paid',31500,976892);
INSERT INTO order_items(order_item_id,order_id,prod_id,building_id,order_quantity,order_price)
VALUES (976891,976891,976890,1,3,10500),(976892,976892,976890,1,9,31500);
INSERT INTO payment_refund(refund_id,payment_id,refund_price,refund_st) VALUES (976891,976891,3500,'done');
INSERT INTO payment_refund_item(refund_id,order_item_id,quantity) VALUES (976891,976891,1);
