-- People who saved a piece on their wishlist hear about a lower price too, not only those who have it in their bag.
create or replace function private.on_product_saved() returns trigger
language plpgsql security definer set search_path = '' as $$
declare
  price_now numeric;
  price_before numeric;
  rupees text;
  page text;
  label text;
begin
  -- Set here and not above, so that the exception handler below also covers these lines.
  price_now := private.price_today(new);
  page := '/product/' || coalesce(nullif(new.slug, ''), new.id);
  label := left(coalesce(nullif(new.name, ''), 'A new piece'), 80);
  if not private.is_listed(new.status, new.visibility) then
    delete from public.shop_notifications where item_id = new.id and source = 'auto';
    return null;
  end if;
  rupees := '₹' || trim(to_char(price_now, 'FM999,999,999'));
  if not exists (select 1 from private.announced_items where key = 'product:' || new.id) then
    perform private.announce('product', new.id, 'product:' || new.id, 'New in: ' || label,
      coalesce('Now in the shop for ' || rupees || '.', 'Now in the shop.'), page, new.image,
      '%s new pieces are in', '/categories?tag=New');
    return null;
  end if;
  if tg_op = 'INSERT' then return null; end if;

  price_before := private.price_today(old);
  if price_now > price_before then
    delete from public.shop_notifications where item_id = new.id and kind in ('sale', 'price_drop');
  end if;
  -- The price, the percentage or a new offer must have moved it; losing an old "was" price is not a discount,
  -- and neither is a place in an offer that a cancelled order gave back.
  if price_now < price_before
     and (private.to_rupees(new.price) < private.to_rupees(old.price) or coalesce(new.discount, 0) > coalesce(old.discount, 0)
       or new.offer_id is distinct from old.offer_id) then
    delete from public.shop_notifications where item_id = new.id and kind = 'price_drop';
    insert into public.shop_notifications (kind, title, body, link, image, item_id, user_id, source)
      select 'price_drop', 'Price drop: ' || label,
        case when c.cart @> jsonb_build_array(jsonb_build_object('productId', new.id)) then 'It is in your bag' else 'It is on your wishlist' end
          || ' and now costs ' || rupees || ' instead of ₹' || trim(to_char(price_before, 'FM999,999,999')) || '.',
        page, nullif(new.image, ''), new.id, c.id, 'auto'
      from public.customer_accounts c
      where c.cart @> jsonb_build_array(jsonb_build_object('productId', new.id))
        or c.wishlist @> jsonb_build_array(new.id);
    perform private.announce('sale', new.id, 'sale:' || new.id || ':' || current_date, 'Now for less: ' || label,
      rupees || ' instead of ₹' || trim(to_char(price_before, 'FM999,999,999')) || '.', page, new.image,
      '%s pieces now cost less', '/categories');
  end if;
  return null;
exception when others then
  -- A message is never worth losing the admin's product for.
  raise warning 'No notification for product %: %', new.id, sqlerrm;
  return null;
end $$;
